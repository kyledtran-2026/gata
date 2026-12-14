package net.peaxy.gata.intake.authored;

import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class DecodedTest {

    @Test
    void utf8() {
        Decoded d = Decoded.of("Torque 25 N·m at 20 °C".getBytes(StandardCharsets.UTF_8));

        assertThat(d.text()).isEqualTo("Torque 25 N·m at 20 °C");
        assertThat(d.charset()).isEqualTo("UTF-8");
    }

    @Test
    void utf8ByteOrderMarkIsDropped() {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'H', 'i'};

        assertThat(Decoded.of(bom).text()).isEqualTo("Hi");
    }

    @Test
    void utf16ByteOrderMarks() {
        byte[] le = concat(new byte[]{(byte) 0xFF, (byte) 0xFE}, "Pump °C".getBytes(StandardCharsets.UTF_16LE));
        byte[] be = concat(new byte[]{(byte) 0xFE, (byte) 0xFF}, "Pump °C".getBytes(StandardCharsets.UTF_16BE));

        assertThat(Decoded.of(le)).isEqualTo(new Decoded("Pump °C", "UTF-16LE"));
        assertThat(Decoded.of(be)).isEqualTo(new Decoded("Pump °C", "UTF-16BE"));
    }

    @Test
    void windows1252WhenNotUtf8() {
        // Notepad's "ANSI": curly quotes 0x93/0x94 and the degree sign 0xB0 are not valid UTF-8.
        byte[] ansi = "“Hot” at 90 °F".getBytes(Charset.forName("windows-1252"));

        Decoded d = Decoded.of(ansi);

        assertThat(d.text()).isEqualTo("“Hot” at 90 °F");
        assertThat(d.charset()).isEqualTo("windows-1252");
    }

    @Test
    void lineEndsBecomeLf() {
        assertThat(Decoded.of("a\r\nb\rc\nd".getBytes(StandardCharsets.UTF_8)).text()).isEqualTo("a\nb\nc\nd");
    }

    @Test
    void emptyFile() {
        assertThat(Decoded.of(new byte[0])).isEqualTo(new Decoded("", "UTF-8"));
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
