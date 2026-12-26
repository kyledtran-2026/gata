package net.peaxy.gata.intake.ingestion.worker;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.peaxy.gata.intake.dev.DevEnvService;
import net.peaxy.gata.intake.ingestion.IngestionService;
import net.peaxy.gata.intake.ingestion.RunRefreshService;
import net.peaxy.gata.intake.ingestion.RunRefreshService.ProjectRefresh;
import net.peaxy.gata.intake.ingestion.model.Completeness;
import net.peaxy.gata.intake.ingestion.model.RunStatus;
import net.peaxy.gata.intake.ingestion.model.RunStepResult;
import net.peaxy.gata.intake.ingestion.model.UploadResult;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.llm.failure.FailedCall;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository.Detail;
import net.peaxy.gata.intake.llm.failure.LlmFailureRepository.Summary;
import net.peaxy.gata.intake.llm.failure.LlmFailureService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * Step outcomes end to end (claude/step-outcomes.md): a document whose optional step 600 leaves
 * items failed completes with gaps and becomes searchable, its failed calls are stored and replay
 * exactly, and a gap refresh redoes only those items.
 *
 * <p>The chat model is a stub served by this test ({@link StubChat}). It answers question requests
 * with as many questions as the schema asks for, except for two chunks, which it finds by a marker
 * in their text: one it cuts off at max-tokens (a repetition loop), the other it answers after the
 * request timeout (a gateway timeout). Parsing (step 210, a txt file, no MinerU) and embedding (step
 * 700) use the real services of the integration environment, so the embedding server must be up.
 *
 * <p>The test runs the real worker against the shared development database. It needs no other
 * GATA instance running (another worker could take the run and call the real chat server), and
 * no run waiting in the database (this worker would take it and call the stub): it is skipped
 * when one is. The customer it creates is purged at the end, objects included.
 */
@Tag("integration")
@SpringBootTest
class StepOutcomesIntegrationTest {

    /** In the text of the chunk the stub cuts off, twice: the first call and the retry. */
    static final String CUT_OFF = "KX-CUTOFF-77";
    /** In the text of the chunk the stub answers too late. */
    static final String SLOW = "KX-SLOW-31";
    /** The chat request timeout this test runs with; the stub waits longer for {@link #SLOW}. */
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);
    static final Duration COMPLETION_TIMEOUT = Duration.ofMinutes(5);

    static final StubChat STUB = StubChat.start();

    @DynamicPropertySource
    static void chatModel(DynamicPropertyRegistry registry) {
        registry.add("gata.llm.chat.url", STUB::baseUrl);
        registry.add("gata.llm.chat.model", () -> StubChat.MODEL);
        registry.add("gata.llm.chat.request-timeout", REQUEST_TIMEOUT::toString);
        // Retries are for 5xx and connection errors; the stub answers 200, so none should happen.
        registry.add("gata.llm.chat.max-retries", () -> "0");
        registry.add("gata.llm.startup-check.mode", () -> "OFF");
        // Only step 600 calls the chat model here, so every call the stub sees is a question request.
        registry.add("gata.context.enabled", () -> "false");
        registry.add("gata.worker.enabled", () -> "true");
        // One question request at a time, as the stub's cut-off and timeout cases assume.
        registry.add("gata.llm.chat.max-concurrent-calls", () -> "1");
        registry.add("gata.dev.api-enabled", () -> "true");
    }

    @Autowired
    JdbcClient jdbc;
    @Autowired
    JsonMapper json;
    @Autowired
    IngestionService ingestion;
    @Autowired
    RunRefreshService refreshes;
    @Autowired
    LlmFailureService failures;
    @Autowired
    DevEnvService dev;

    private UUID customer;
    private UUID project;

    @BeforeEach
    void createTenant() {
        Integer waiting = jdbc.sql("""
                        SELECT count(*) FROM gata_run_status
                        WHERE state IN ('QUEUED', 'RUNNING', 'RETRY_WAIT')
                        """)
                .query(Integer.class).single();
        assumeThat(waiting).as("runs waiting in the database; this test's worker would take them").isZero();
        STUB.reset();
        String tag = HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        customer = jdbc.sql("INSERT INTO gata_customers (name, object_name) VALUES (:n, :o) RETURNING id")
                .param("n", "step outcomes test " + tag).param("o", "step-outcomes-test-" + tag)
                .query(UUID.class).single();
        project = jdbc.sql("INSERT INTO gata_projects (customer_id, name, object_name) VALUES (:c, 'manuals', :o) RETURNING id")
                .param("c", customer).param("o", "manuals-" + tag)
                .query(UUID.class).single();
    }

    /**
     * Removes the test's customer with its runs and objects. A run still in progress (the test
     * failed while waiting) refuses the purge; the test's own failure is the one worth reading, so
     * the purge failure is only printed, with the customer to remove by hand.
     */
    @AfterEach
    void purgeTenant() {
        if (customer == null) {
            return;
        }
        try {
            dev.purgeCustomer(customer);
        } catch (RuntimeException e) {
            System.err.println("Could not purge test customer " + customer + ": " + e.getMessage()
                    + "; DELETE /api/v1/dev/customers/" + customer + " once its run has stopped");
        }
    }

    @AfterAll
    static void stopStub() {
        STUB.stop();
    }

    @Test
    void failedQuestionsLeaveAGapThatAFailedRefreshFills() throws Exception {
        UploadResult upload = ingestion.upload(project,
                new MockMultipartFile("file", "pump-maintenance.txt", "text/plain", document()), false);
        UUID runId = upload.runId();

        // ---------------------------------------------------------------- the run completes with a gap
        RunStatus status = awaitCompletion(runId);

        assertThat(status.completeness()).isEqualTo(Completeness.COMPLETE_WITH_GAPS);
        RunStepResult questions = result(status, Step.QUESTIONS);
        assertThat(questions.status()).isEqualTo(RunStepResult.Status.PARTIAL);
        assertThat(questions.itemsFailed()).as("the cut-off chunk and the slow one").isEqualTo(2);
        int meant = questions.itemsTotal() - questions.itemsSkipped();
        assertThat(questions.itemsOk()).isEqualTo(meant - 2);
        assertThat(questions.coverage()).isLessThan(BigDecimal.ONE);
        assertThat(questions.error()).as("the first failed chunk in document order is the cut-off one")
                .contains("cut off");
        assertThat(result(status, Step.EMBED).status()).isEqualTo(RunStepResult.Status.DONE);
        assertThat(result(status, Step.CHUNK).itemsTotal()).as("chunking has no items").isNull();

        // Searchable despite the gap: the run is the document's active run.
        assertThat(jdbc.sql("SELECT active_run_id FROM gata_documents WHERE id = :d")
                .param("d", upload.documentId()).query(UUID.class).single()).isEqualTo(runId);
        assertThat(jdbc.sql("SELECT state FROM gata_run_status WHERE run_id = :r")
                .param("r", runId).query(String.class).single()).isEqualTo("COMPLETED_WITH_GAPS");
        assertThat(jdbc.sql("SELECT gap_steps::text FROM gata_run_status WHERE run_id = :r")
                .param("r", runId).query(String.class).single()).isEqualTo("{" + Step.QUESTIONS.id()
                + ","+Step.DOCUMENT_FACETS.id()+"}");

        // ---------------------------------------------------------------- the failed calls are stored
        List<Summary> failed = failures.forRun(runId, Step.QUESTIONS, null);
        assertThat(failed).extracting(Summary::kind).containsExactlyInAnyOrder(
                FailedCall.Kind.TRUNCATED, FailedCall.Kind.TRUNCATED, FailedCall.Kind.TIMED_OUT);
        Map<String, List<Summary>> byItem = failed.stream().collect(Collectors.groupingBy(Summary::itemKey));
        assertThat(byItem).hasSize(2);
        List<Summary> cutOff = byItem.values().stream()
                .filter(calls -> calls.getFirst().kind() == FailedCall.Kind.TRUNCATED).findFirst().orElseThrow();
        assertThat(cutOff).extracting(Summary::callNo).containsExactlyInAnyOrder(1, 2);
        assertThat(cutOff).allSatisfy(s -> assertThat(s.chunkId()).isNotNull());

        // The stored request is a body the stub received. Compared as trees: Postgres stores JSONB
        // with its own key order, and object equality ignores order.
        Summary first = cutOff.stream().filter(s -> s.callNo() == 1).findFirst().orElseThrow();
        Detail detail = failures.detail(runId, first.id());
        assertThat(detail.response()).isNotNull();
        assertThat(detail.response().get("finishReason").asString()).isEqualTo("length");
        assertThat(STUB.received()).contains(canonical(detail.request()));

        // ---------------------------------------------------------------- replaying reproduces it
        ObjectNode replay = failures.request(runId, first.id(), null, true);
        assertThat(canonical(replay)).isEqualTo(canonical(detail.request()));
        JsonNode answer = STUB.post(json, replay);
        assertThat(answer.get("choices").get(0).get("finish_reason").asString()).isEqualTo("length");

        // ---------------------------------------------------------------- a gap refresh fills it
        STUB.heal();
        ProjectRefresh refresh = refreshes.refreshProject(project, Step.QUESTIONS, Refresh.Mode.FAILED, true);
        assertThat(refresh.requested()).extracting(RunRefreshService.RequestedRun::runId).containsExactly(runId);

        RunStatus filled = awaitCompletion(runId);

        assertThat(filled.completeness()).isEqualTo(Completeness.COMPLETE);
        RunStepResult refilled = result(filled, Step.QUESTIONS);
        assertThat(refilled.status()).isEqualTo(RunStepResult.Status.DONE);
        assertThat(refilled.itemsOk()).isEqualTo(meant);
        assertThat(refilled.coverage()).isEqualByComparingTo("1");
        assertThat(STUB.callsSinceHeal()).as("only the two failed chunks were asked again").isEqualTo(3);
        assertThat(failures.forRun(runId, Step.QUESTIONS, null)).as("failure records go with the failure").isEmpty();
        assertThat(jdbc.sql("SELECT state FROM gata_run_status WHERE run_id = :r")
                .param("r", runId).query(String.class).single()).isEqualTo("COMPLETED");
    }

    // ---------------------------------------------------------------- helpers

    /** Waits for the run to complete (completed_at set), failing the test if it FAILED or takes too long. */
    private RunStatus awaitCompletion(UUID runId) throws InterruptedException {
        Instant deadline = Instant.now().plus(COMPLETION_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            RunStatus status = ingestion.runStatus(runId);
            assertThat(status.stepStatus().name()).as("run %s: %s", runId, status.error()).isNotEqualTo("FAILED");
            if (status.completedAt() != null) {
                return status;
            }
            Thread.sleep(1000);
        }
        throw new AssertionError("Run " + runId + " did not complete within " + COMPLETION_TIMEOUT);
    }

    private static RunStepResult result(RunStatus status, Step step) {
        return status.results().stream().filter(r -> r.step() == step).findFirst()
                .orElseThrow(() -> new AssertionError("No result for step " + step + " in " + status.results()));
    }

    /**
     * The tree as the stub would parse it from text, so a stored tree and a received body compare
     * without number-type noise (an int written as a long, a double as a BigDecimal).
     */
    private static JsonNode canonical(JsonNode node) {
        return STUB.reparse(node);
    }

    /**
     * Five sections, each long enough to be a chunk of its own (above the profile's minTokens, so
     * no section is joined with its sibling) and to get questions. The markers sit in the second
     * and fourth.
     */
    static byte[] document() {
        String body = """
                HYDRAULIC PUMP MAINTENANCE

                7-1 PUMP

                7-1.1 Description

                The hydraulic pump is a variable displacement axial piston pump driven from the accessory
                gearbox. It delivers fluid at a rated pressure of 3000 psi and a maximum flow of 12 gallons
                per minute. A compensator holds the outlet pressure constant by changing the angle of the
                swash plate as the system demand changes. A case drain line returns internal leakage to the
                reservoir and carries heat away from the rotating group. The pump is mounted on a quick
                attach flange so it can be changed without draining the whole system.

                7-1.2 Inspection

                Inspect the pump at every scheduled service. Look for fluid on the mounting flange, on the
                case drain fitting, and below the shaft seal. Check the electrical connector of the pressure
                switch for corrosion and bent pins. Record the case drain flow with the system at rated
                pressure; a flow above the limit means internal wear of the rotating group. Reference
                %s for the inspection card. Report any damage to the maintenance supervisor before the
                aircraft is returned to service, and attach the measured values to the work order.

                7-1.3 Removal

                Remove the pump as follows. Relieve the system pressure and drain the reservoir into a
                clean container. Disconnect the pressure line, the suction line, and the case drain line,
                and cap all three lines and fittings. Disconnect the electrical connector of the pressure
                switch. Support the pump, remove the quick attach clamp, and lift the pump off the gearbox
                pad. Discard the O-ring of the mounting flange and cover the pad to keep dirt out.

                7-1.4 Installation

                Install a new O-ring on the mounting flange and lubricate it with system fluid. Fill the
                pump case with clean fluid through the case drain port before installation. Align the
                drive spline with the gearbox and seat the pump on the pad. Install the quick attach
                clamp and torque it to 50 to 60 lb-in. Connect the lines and the electrical connector.
                Reference %s for the torque card. Service the reservoir and bleed the system before the
                first run of the pump.

                7-1.5 Operational check

                Start the system and run the pump at idle for five minutes. Check for leaks at every
                fitting that was disconnected. Raise the demand and check that the outlet pressure stays
                within 2900 to 3100 psi. Measure the case drain flow again and compare it with the limit.
                Shut the system down, check the reservoir level, and fill to the FULL mark. Record the
                results of the check on the work order and sign the maintenance record.
                """.formatted(CUT_OFF, SLOW);
        return body.getBytes(StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- the stub chat model

    /**
     * An OpenAI-compatible chat server for this test: /v1/models and /v1/chat/completions. Each
     * request runs on its own virtual thread, so the slow answer holds up nothing else. It records
     * every body it receives, parsed.
     */
    static final class StubChat {

        static final String MODEL = "stub-chat";

        private final HttpServer server;
        private final JsonMapper json = JsonMapper.builder().build();
        private final List<JsonNode> received = new CopyOnWriteArrayList<>();
        private final AtomicBoolean healed = new AtomicBoolean();
        private final AtomicInteger callsSinceHeal = new AtomicInteger();
        private final AtomicInteger questionNo = new AtomicInteger();

        private StubChat(HttpServer server) {
            this.server = server;
        }

        static StubChat start() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                StubChat stub = new StubChat(server);
                server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
                server.createContext("/v1/models", stub::models);
                server.createContext("/v1/chat/completions", stub::completions);
                server.start();
                return stub;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        }

        void reset() {
            received.clear();
            healed.set(false);
            callsSinceHeal.set(0);
        }

        /** From now on every chunk is answered normally, as after fixing the model server. */
        void heal() {
            healed.set(true);
            callsSinceHeal.set(0);
        }

        int callsSinceHeal() {
            return callsSinceHeal.get();
        }

        List<JsonNode> received() {
            return List.copyOf(received);
        }

        void stop() {
            server.stop(0);
        }

        /** The node written out and parsed again with the stub's own mapper, as a received body is. */
        JsonNode reparse(JsonNode node) {
            return json.readTree(json.writeValueAsString(node));
        }

        /** Sends a request body to the stub as a client would, and returns its answer. */
        JsonNode post(JsonMapper mapper, JsonNode body) throws IOException, InterruptedException {
            try (HttpClient client = HttpClient.newHttpClient()) {
                HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(baseUrl() + "/chat/completions"))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                return mapper.readTree(response.body());
            }
        }

        private void models(HttpExchange exchange) throws IOException {
            send(exchange, Map.of("object", "list", "data", List.of(Map.of("id", MODEL, "owned_by", "test"))));
        }

        private void completions(HttpExchange exchange) throws IOException {
            String text = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode body = json.readTree(text);
            received.add(body);
            if (healed.get()) {
                callsSinceHeal.incrementAndGet();
            }
            boolean cutOff = !healed.get() && text.contains(CUT_OFF);
            boolean slow = !healed.get() && text.contains(SLOW);
            if (slow) {
                sleep(REQUEST_TIMEOUT.multipliedBy(3));
            }
            int count = maxItems(body);
            String content = cutOff
                    ? "{\"questions\": [\"What is the case drain flow limit of the pump, the case drain flow limit of the"
                    : json.writeValueAsString(Map.of("questions", questions(count)));
            send(exchange, Map.of(
                    "id", "stub-" + UUID.randomUUID(),
                    "object", "chat.completion",
                    "model", MODEL,
                    "choices", List.of(Map.of(
                            "index", 0,
                            "message", Map.of("role", "assistant", "content", content),
                            "finish_reason", cutOff ? "length" : "stop")),
                    "usage", Map.of("prompt_tokens", text.length() / 4, "completion_tokens", cutOff ? 4096 : 20 * count)));
        }

        /** The count the response schema asks for, so the set is complete and never redone as too few. */
        private static int maxItems(JsonNode body) {
            JsonNode max = body.at("/response_format/json_schema/schema/properties/questions/maxItems");
            return max.isMissingNode() || max.isNull() ? 3 : max.asInt();
        }

        /** Distinct questions over the whole test, so no two chunks share a question text. */
        private List<String> questions(int count) {
            return IntStream.range(0, count)
                    .mapToObj(i -> "What does procedure step number " + questionNo.incrementAndGet() + " require?")
                    .toList();
        }

        private void send(HttpExchange exchange, Object answer) throws IOException {
            byte[] bytes = json.writeValueAsBytes(answer);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            try {
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (IOException clientGone) {
                // The slow answer arrives after GATA gave up on it; nothing reads it any more.
            } finally {
                exchange.close();
            }
        }

        private static void sleep(Duration duration) {
            try {
                Thread.sleep(duration);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
