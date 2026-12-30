package skadistats.clarity.source;

import org.testng.annotations.Test;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.expectThrows;

public class SourceHeaderTest {

    @Test
    public void propagatesStreamFailure() throws IOException {
        var failure = new SocketTimeoutException("read timed out");
        try (var source = new InputStreamSource(new InputStream() {
            @Override
            public int read() throws IOException {
                throw failure;
            }
        })) {
            assertSame(expectThrows(SocketTimeoutException.class, source::determineEngineType), failure);
        }
    }

    @Test
    public void distinguishesTruncatedHeaderFromUnknownMagic() throws IOException {
        try (var source = new InputStreamSource(new ByteArrayInputStream(new byte[7]))) {
            expectThrows(EOFException.class, source::determineEngineType);
        }
        try (var source = new InputStreamSource(new ByteArrayInputStream(new byte[8]))) {
            var error = expectThrows(IOException.class, source::determineEngineType);
            assertEquals(error.getMessage(), "given stream does not seem to contain a valid replay");
        }
    }

}
