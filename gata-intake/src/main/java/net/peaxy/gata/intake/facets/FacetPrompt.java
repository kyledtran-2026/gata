package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.facet.FacetKind;
import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.PromptVersion;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * What the chat model is asked in step 650. The evidence comes before the value in the schema, so the
 * model has quoted the document before it decides what the quote says.
 */
public final class FacetPrompt {

    static final String SYSTEM = """
            You catalog technical documents. You are given the file name, the title, the first pages, \
            the chapter titles, and passages of one document that name a model. List what the whole \
            document covers, so that a person who asks about a piece of equipment is sent to the right \
            document.

            Kinds of facts:
            - MAKE: the manufacturer of the equipment covered, such as "Peterbilt".
            - MODEL: one model covered, such as "520" or "T680". One entry for each model, never a list.
            - COMPONENT: a named product the document is about, such as "PACCAR PX-9" or "Eaton Endurant". \
            Never a class of parts such as "engine" or "brakes".
            - YEAR: a model year or edition year the document is for, as four digits.
            - DOC_TYPE: the kind of document, such as "Operator's Manual".

            Rules:
            - List only what the document covers. Leave out equipment it only mentions, for example an \
            engine a truck can be ordered with, a tool, or another manual it refers to.
            - A manual for a truck covers the truck. A manual for an engine or an axle covers that \
            component, not the trucks it is built into.
            - evidence: the words of the document that show the fact, copied exactly, at most one \
            sentence. Copy only the document's words, without labels such as "File name:".
            - value: only what the evidence says. Never complete a series or add a model from your own \
            knowledge.
            - A number after an entry of an index or a table of contents is a page, not a model: \
            "Transmission 27, 33" names no model.
            - A number in the file name may be an upload number or a date, not a model.
            - Leave a kind out when the text does not show it. An empty list is a correct answer.""";

    static final String USER = """
            %s
            List the facts that say what this document covers.
            """;

    static final int MAX_ITEMS = 40;

    static final JsonSchema SCHEMA = new JsonSchema("document_facets", JsonSchema.ordered(
            "type", "object",
            "properties", Map.of("facets", JsonSchema.ordered(
                    "type", "array",
                    "maxItems", MAX_ITEMS,
                    "items", JsonSchema.ordered(
                            "type", "object",
                            "properties", JsonSchema.ordered(
                                    "evidence", Map.of("type", "string", "minLength", 1, "maxLength", 300),
                                    "facet", Map.of("type", "string",
                                            "enum", Arrays.stream(FacetKind.values()).map(FacetKind::code).toList()),
                                    "value", Map.of("type", "string", "minLength", 1, "maxLength", 100)),
                            "required", List.of("evidence", "facet", "value"),
                            "additionalProperties", false))),
            "required", List.of("facets"),
            "additionalProperties", false));

    /** Changes exactly when the prompts or the schema change; a set made under another version is made again. */
    public static final String VERSION = PromptVersion.of(SYSTEM, USER, SCHEMA.schema());

    private FacetPrompt() {
    }

    static String user(FacetInput input) {
        return USER.formatted(input.prompt());
    }
}
