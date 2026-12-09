/*
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS HEADER.
 *
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * Oracle licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package encoding;

import com.sun.xml.fastinfoset.EncodingConstants;
import com.sun.xml.fastinfoset.QualifiedName;
import com.sun.xml.fastinfoset.dom.DOMDocumentParser;
import com.sun.xml.fastinfoset.sax.AttributesHolder;
import com.sun.xml.fastinfoset.sax.SAXDocumentParser;
import com.sun.xml.fastinfoset.sax.SAXDocumentSerializer;
import com.sun.xml.fastinfoset.stax.StAXDocumentParser;
import com.sun.xml.fastinfoset.stax.StAXDocumentSerializer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import junit.framework.TestCase;
import org.w3c.dom.Document;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Decoding of the large length form (32-bit length field) of octet and
 * character strings must not trust the declared length: lengths that do not
 * fit a Java array must be rejected, and the decoder must not allocate
 * buffers sized by the declared length before the octets have been read.
 */
public class LargeLengthDecodingTest extends TestCase {

    private static final int CONTENT_LENGTH = 1000;
    private static final char ATTRIBUTE_CHAR = 'a';
    private static final char TEXT_CHAR = 'b';

    // Raw values of the 32-bit length field
    private static final int[] ILLEGAL_LENGTHS = {0x7fffffff, 0x80000000, 0xffffffff, 0x7ffffff0};
    // Huge but legal declared length: ~256 MiB
    private static final int HUGE_LENGTH = 0x0fffffff;

    private static final int MAX_EXPECTED_BUFFER = 64 * 1024;
    // content written before the crafted string, so that the string starts
    // close to the end of the decoder's default 1024 octet buffer
    private static final int HIGH_OFFSET_PREFIX = 800;

    private enum Kind { SAX, STAX, DOM }

    // character information item (CII), UTF-8, large length
    public void testCharacterContentIllegalLength() throws Exception {
        for (int length : ILLEGAL_LENGTHS) {
            for (Kind kind : Kind.values()) {
                byte[] doc = craft(TEXT_CHAR, length, true);
                assertIllegalLength(kind, doc, length);
            }
        }
    }

    // non identifying string (attribute value), UTF-8, large length
    public void testAttributeValueIllegalLength() throws Exception {
        for (int length : ILLEGAL_LENGTHS) {
            for (Kind kind : Kind.values()) {
                byte[] doc = craft(ATTRIBUTE_CHAR, length, true);
                assertIllegalLength(kind, doc, length);
            }
        }
    }

    public void testCharacterContentHugeLengthTruncated() throws Exception {
        for (Kind kind : Kind.values()) {
            assertNoEagerAllocation(kind, craft(TEXT_CHAR, HUGE_LENGTH, true));
        }
    }

    public void testAttributeValueHugeLengthTruncated() throws Exception {
        for (Kind kind : Kind.values()) {
            assertNoEagerAllocation(kind, craft(ATTRIBUTE_CHAR, HUGE_LENGTH, true));
        }
    }

    // lengths close to the maximum for a string that starts deep into the octet buffer:
    // offset + length must not overflow and skip reading the octets
    public void testCharacterContentMaxLengthAtHighOffset() throws Exception {
        for (int length : maxLengths(EncodingConstants.OCTET_STRING_LENGTH_7TH_BIT_MEDIUM_LIMIT)) {
            for (Kind kind : Kind.values()) {
                assertNoEagerAllocation(kind, craft(TEXT_CHAR, length, true, HIGH_OFFSET_PREFIX));
            }
        }
    }

    public void testAttributeValueMaxLengthAtHighOffset() throws Exception {
        for (int length : maxLengths(EncodingConstants.OCTET_STRING_LENGTH_5TH_BIT_MEDIUM_LIMIT)) {
            for (Kind kind : Kind.values()) {
                assertNoEagerAllocation(kind, craft(ATTRIBUTE_CHAR, length, true, HIGH_OFFSET_PREFIX));
            }
        }
    }

    // raw values of the length field giving decoded lengths of
    // Integer.MAX_VALUE and Integer.MAX_VALUE - 100
    private static int[] maxLengths(int limit) {
        return new int[] {Integer.MAX_VALUE - limit, Integer.MAX_VALUE - limit - 100};
    }

    // large, legitimate content delivered by a stream returning small chunks
    public void testLargeContentInSmallChunks() throws Exception {
        final int size = 100_000;
        byte[] doc = encode(repeat(ATTRIBUTE_CHAR, size), repeat(TEXT_CHAR, size));

        StAXDocumentParser stax = new StAXDocumentParser(new ChunkedInputStream(doc, 7));
        assertEquals(XMLStreamConstants.START_DOCUMENT, stax.getEventType());
        assertEquals(XMLStreamConstants.START_ELEMENT, stax.next());
        assertEquals(repeat(ATTRIBUTE_CHAR, size), stax.getAttributeValue(0));
        assertEquals(XMLStreamConstants.CHARACTERS, stax.next());
        assertEquals(repeat(TEXT_CHAR, size), stax.getText());

        Document d = newDocument();
        new DOMDocumentParser().parse(d, new ChunkedInputStream(doc, 7));
        assertEquals(repeat(ATTRIBUTE_CHAR, size), d.getDocumentElement().getAttribute("a"));
        assertEquals(repeat(TEXT_CHAR, size), d.getDocumentElement().getTextContent());

        SAXDocumentParser sax = new SAXDocumentParser();
        StringBuilder text = new StringBuilder();
        sax.setContentHandler(new DefaultHandler() {
            @Override
            public void characters(char[] ch, int start, int length) {
                text.append(ch, start, length);
            }
        });
        sax.parse(new InputSource(new ChunkedInputStream(doc, 7)));
        assertEquals(repeat(TEXT_CHAR, size), text.toString());
    }

    private void assertIllegalLength(Kind kind, byte[] doc, int length) {
        Throwable t = parse(kind, newParser(kind), doc);
        assertNotNull(kind + ": length 0x" + Integer.toHexString(length) + " accepted", t);
        IOException ioe = find(t, IOException.class);
        assertNotNull(kind + ": unexpected failure " + t, ioe);
        assertTrue(kind + ": unexpected message " + ioe.getMessage(),
                ioe.getMessage() != null && ioe.getMessage().contains("Illegal length"));
    }

    private void assertNoEagerAllocation(Kind kind, byte[] doc) {
        Object parser = newParser(kind);
        Throwable t = parse(kind, parser, doc);
        assertNotNull(kind + ": truncated document accepted", t);
        assertNotNull(kind + ": unexpected failure " + t, find(t, EOFException.class));
        int capacity = octetBufferCapacity(parser);
        assertTrue(kind + ": octet buffer grown to " + capacity
                + " octets for a document of " + doc.length + " octets",
                capacity <= MAX_EXPECTED_BUFFER);
        int charCapacity = charBufferCapacity(parser);
        assertTrue(kind + ": char buffer grown to " + charCapacity
                + " chars for a document of " + doc.length + " octets",
                charCapacity <= MAX_EXPECTED_BUFFER);
    }

    private static Object newParser(Kind kind) {
        switch (kind) {
            case SAX: return new Sax();
            case STAX: return new StAX();
            default: return new Dom();
        }
    }

    private static int octetBufferCapacity(Object parser) {
        if (parser instanceof Sax) return ((Sax) parser).capacity();
        if (parser instanceof StAX) return ((StAX) parser).capacity();
        return ((Dom) parser).capacity();
    }

    private static int charBufferCapacity(Object parser) {
        if (parser instanceof Sax) return ((Sax) parser).charCapacity();
        if (parser instanceof StAX) return ((StAX) parser).charCapacity();
        return ((Dom) parser).charCapacity();
    }

    // Returns the failure, or null when the document was parsed
    private static Throwable parse(Kind kind, Object parser, byte[] doc) {
        try {
            switch (kind) {
                case SAX:
                    ((Sax) parser).parse(new InputSource(new ByteArrayInputStream(doc)));
                    break;
                case STAX:
                    StAX stax = (StAX) parser;
                    stax.setInputStream(new ByteArrayInputStream(doc));
                    while (stax.hasNext()) {
                        stax.next();
                    }
                    break;
                default:
                    ((Dom) parser).parse(newDocument(), new ByteArrayInputStream(doc));
            }
            return null;
        } catch (Exception e) {
            assertNull(kind + ": runtime exception leaked " + e, find(e, RuntimeException.class));
            return e;
        } catch (OutOfMemoryError e) {
            fail(kind + ": " + e);
            return e;
        }
    }

    private static <T extends Throwable> T find(Throwable t, Class<T> type) {
        while (t != null) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
            Throwable cause = t.getCause();
            if (cause == null && t instanceof javax.xml.stream.XMLStreamException) {
                cause = ((javax.xml.stream.XMLStreamException) t).getNestedException();
            }
            if (cause == null && t instanceof org.xml.sax.SAXException) {
                cause = ((org.xml.sax.SAXException) t).getException();
            }
            t = cause == t ? null : cause;
        }
        return null;
    }

    /**
     * Encode a document with a large attribute value and large character content,
     * then replace the 32-bit length field of the string made of {@code c}
     * with {@code length} and, if {@code truncate}, drop everything after it.
     */
    private static byte[] craft(char c, int length, boolean truncate) throws Exception {
        return craft(c, length, truncate, 0);
    }

    private static byte[] craft(char c, int length, boolean truncate, int prefixLength) throws Exception {
        String content = repeat(c, CONTENT_LENGTH);
        byte[] doc = encode(repeat(ATTRIBUTE_CHAR, CONTENT_LENGTH), repeat(TEXT_CHAR, CONTENT_LENGTH), prefixLength);
        byte[] marker = content.getBytes("US-ASCII");
        int start = indexOf(doc, marker);
        assertTrue("string not found in encoded document", start >= 4);
        int lengthField = start - 4;
        doc[lengthField] = (byte) (length >>> 24);
        doc[lengthField + 1] = (byte) (length >>> 16);
        doc[lengthField + 2] = (byte) (length >>> 8);
        doc[lengthField + 3] = (byte) length;
        return truncate ? Arrays.copyOf(doc, start) : doc;
    }

    private static byte[] encode(String attributeValue, String text) throws Exception {
        return encode(attributeValue, text, 0);
    }

    private static byte[] encode(String attributeValue, String text, int prefixLength) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StAXDocumentSerializer serializer = new StAXDocumentSerializer();
        serializer.setOutputStream(out);
        XMLStreamWriter w = serializer;
        w.writeStartDocument();
        w.writeStartElement("root");
        if (prefixLength > 0) {
            w.writeStartElement("p");
            w.writeCharacters(repeat('c', prefixLength));
            w.writeEndElement();
            w.writeStartElement("e");
        }
        w.writeAttribute("a", attributeValue);
        w.writeCharacters(text);
        if (prefixLength > 0) {
            w.writeEndElement();
        }
        w.writeEndElement();
        w.writeEndDocument();
        w.close();
        return out.toByteArray();
    }

    private static int indexOf(byte[] data, byte[] pattern) {
        outer:
        for (int i = 0; i <= data.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static String repeat(char c, int n) {
        char[] chars = new char[n];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static Document newDocument() throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        return dbf.newDocumentBuilder().newDocument();
    }

    private static final class Sax extends SAXDocumentParser {
        int capacity() { return _octetBuffer.length; }
        int charCapacity() { return _charBuffer.length; }
    }

    private static final class StAX extends StAXDocumentParser {
        int capacity() { return _octetBuffer.length; }
        int charCapacity() { return _charBuffer.length; }
    }

    private static final class Dom extends DOMDocumentParser {
        int capacity() { return _octetBuffer.length; }
        int charCapacity() { return _charBuffer.length; }
    }

    private static final class ChunkedInputStream extends InputStream {
        private final ByteArrayInputStream in;
        private final int chunk;

        ChunkedInputStream(byte[] data, int chunk) {
            this.in = new ByteArrayInputStream(data);
            this.chunk = chunk;
        }

        @Override
        public int read() {
            return in.read();
        }

        @Override
        public int read(byte[] b, int off, int len) {
            return in.read(b, off, Math.min(len, chunk));
        }
    }

    // --- tests contributed in the review of the initial fix --------------------

    /**
     * A raw 4-byte length whose value, once the decoder adds a MEDIUM_LIMIT
     * offset, exceeds {@link Integer#MAX_VALUE} and overflows to a negative
     * buffer size. Pre-fix this triggered {@link NegativeArraySizeException}.
     */
    private static final byte[] OVERFLOW_LENGTH =
            {(byte) 0x7f, (byte) 0xff, (byte) 0xff, (byte) 0xff};

    /**
     * A raw 4-byte length that decodes directly to a negative int (-1), caught
     * by the {@code length < 0} half of the guard.
     */
    private static final byte[] NEGATIVE_LENGTH =
            {(byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff};

    // Flag bytes that route the decoder into each *_LARGE_LENGTH branch.
    private static final int CII_UTF8_LARGE =
            EncodingConstants.CHARACTER_CHUNK
            | EncodingConstants.CHARACTER_CHUNK_UTF_8_FLAG
            | EncodingConstants.OCTET_STRING_LENGTH_7TH_BIT_LARGE_FLAG;   // 0x83
    private static final int CII_UTF16_LARGE =
            EncodingConstants.CHARACTER_CHUNK
            | EncodingConstants.CHARACTER_CHUNK_UTF_16_FLAG
            | EncodingConstants.OCTET_STRING_LENGTH_7TH_BIT_LARGE_FLAG;   // 0x87
    private static final int NISTRING_UTF8_LARGE =
            EncodingConstants.NISTRING_UTF_8_FLAG
            | EncodingConstants.OCTET_STRING_LENGTH_5TH_BIT_LARGE_FLAG;   // 0x0c
    private static final int NISTRING_UTF16_LARGE =
            EncodingConstants.NISTRING_UTF_16_FLAG
            | EncodingConstants.OCTET_STRING_LENGTH_5TH_BIT_LARGE_FLAG;   // 0x1c

    /**
     * Serialize a valid document {@code <e>AAA…</e>} whose character content is
     * long enough (>= MEDIUM_LIMIT octets) that the serializer emits the
     * CII UTF-8 <em>large</em> length form, then return the bytes. The 4 length
     * octets sit immediately after the {@link #CII_UTF8_LARGE} flag byte.
     */
    private static byte[] validCharacterContentDocument(int nchars) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        SAXDocumentSerializer s = new SAXDocumentSerializer();
        s.setOutputStream(baos);
        char[] big = new char[nchars];
        Arrays.fill(big, 'A');
        s.startDocument();
        s.startElement("", "e", "e", new AttributesHolder());
        s.characters(big, 0, big.length);
        s.endElement("", "e", "e");
        s.endDocument();
        return baos.toByteArray();
    }

    /**
     * Serialize a valid document {@code <e a="AAA…"/>} whose attribute value is
     * long enough that the serializer emits the NISTRING UTF-8 large length
     * form. The 4 length octets sit immediately after the
     * {@link #NISTRING_UTF8_LARGE} flag byte.
     */
    private static byte[] validAttributeDocument(int nchars) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        SAXDocumentSerializer s = new SAXDocumentSerializer();
        s.setOutputStream(baos);
        char[] big = new char[nchars];
        Arrays.fill(big, 'A');
        AttributesHolder atts = new AttributesHolder();
        atts.addAttribute(new QualifiedName("", "", "a", "a"), new String(big));
        s.startDocument();
        s.startElement("", "e", "e", atts);
        s.endElement("", "e", "e");
        s.endDocument();
        return baos.toByteArray();
    }

    /** Index of the first byte equal to {@code flag} in {@code doc}. */
    private static int indexOfFlag(byte[] doc, int flag) {
        for (int i = 0; i < doc.length; i++) {
            if ((doc[i] & 0xff) == (flag & 0xff)) {
                return i;
            }
        }
        fail("flag byte 0x" + Integer.toHexString(flag & 0xff)
                + " not found in serialized document");
        return -1; // unreachable
    }

    /**
     * Build a malformed document: take a valid document prefix up to and
     * including the routing flag byte, overwrite the flag with {@code flag},
     * append the given 4-byte length, and truncate there. The decoder
     * throws on the length before any content octet is read, so no trailing
     * content is required.
     */
    private static byte[] malformedDocument(byte[] validDoc, int naturalFlag,
            int flag, byte[] declaredLength) {
        int flagIdx = indexOfFlag(validDoc, naturalFlag);
        byte[] out = new byte[flagIdx + 1 + declaredLength.length];
        System.arraycopy(validDoc, 0, out, 0, flagIdx + 1);
        out[flagIdx] = (byte) flag;
        System.arraycopy(declaredLength, 0, out, flagIdx + 1, declaredLength.length);
        return out;
    }

    private static byte[] malformedCharacterContent(int flag, byte[] declaredLength)
            throws Exception {
        return malformedDocument(validCharacterContentDocument(259),
                CII_UTF8_LARGE, flag, declaredLength);
    }

    private static byte[] malformedAttribute(int flag, byte[] declaredLength)
            throws Exception {
        return malformedDocument(validAttributeDocument(300),
                NISTRING_UTF8_LARGE, flag, declaredLength);
    }

    // --- assertion helpers -------------------------------------------------

    /** Assert SAX parsing rejects {@code doc} with an IOException. */
    private static void assertSaxRejected(byte[] doc) {
        SAXDocumentParser parser = new SAXDocumentParser();
        parser.setContentHandler(new DefaultHandler());
        try {
            parser.parse(new ByteArrayInputStream(doc));
            fail("expected IOException for a malformed large length");
        } catch (IOException expected) {
            // correct: out-of-range length rejected cleanly
        } catch (NegativeArraySizeException | OutOfMemoryError e) {
            fail("out-of-range length was not bounds-checked: " + e);
        } catch (Exception other) {
            fail("expected IOException but got " + other);
        }
    }

    /** Assert DOM parsing rejects {@code doc} with an IOException. */
    private static void assertDomRejected(byte[] doc) throws Exception {
        Document d = DocumentBuilderFactory.newInstance()
                .newDocumentBuilder().newDocument();
        DOMDocumentParser parser = new DOMDocumentParser();
        try {
            parser.parse(d, new ByteArrayInputStream(doc));
            fail("expected IOException for a malformed large length");
        } catch (IOException expected) {
            // correct
        } catch (NegativeArraySizeException | OutOfMemoryError e) {
            fail("out-of-range length was not bounds-checked: " + e);
        } catch (java.util.MissingResourceException e) {
            fail("bounds check fired but its error message key is missing: " + e);
        }
    }

    /** Assert StAX parsing rejects {@code doc}; next() wraps FI errors in XMLStreamException. */
    private static void assertStaxRejected(byte[] doc) {
        StAXDocumentParser parser = new StAXDocumentParser(new ByteArrayInputStream(doc));
        try {
            while (parser.hasNext()) {
                parser.next();
            }
            fail("expected the malformed large length to be rejected");
        } catch (XMLStreamException expected) {
            assertTrue("XMLStreamException should wrap an IOException, was: "
                            + expected.getCause(),
                    expected.getCause() instanceof IOException);
        } catch (NegativeArraySizeException | OutOfMemoryError e) {
            fail("out-of-range length was not bounds-checked: " + e);
        }
    }

    // --- tests -------------------------------------------------------------

    /** SAX, character content, UTF-8: overflowing large length is rejected. */
    public void testSaxCiiUtf8LargeLengthOverflowRejected() throws Exception {
        assertSaxRejected(malformedCharacterContent(CII_UTF8_LARGE, OVERFLOW_LENGTH));
    }

    /** SAX, character content, UTF-16: overflowing large length is rejected. */
    public void testSaxCiiUtf16LargeLengthOverflowRejected() throws Exception {
        assertSaxRejected(malformedCharacterContent(CII_UTF16_LARGE, OVERFLOW_LENGTH));
    }

    /** SAX, attribute value, UTF-8: overflowing large length is rejected. */
    public void testSaxNistringUtf8LargeLengthOverflowRejected() throws Exception {
        assertSaxRejected(malformedAttribute(NISTRING_UTF8_LARGE, OVERFLOW_LENGTH));
    }

    /** SAX, attribute value, UTF-16: overflowing large length is rejected. */
    public void testSaxNistringUtf16LargeLengthOverflowRejected() throws Exception {
        assertSaxRejected(malformedAttribute(NISTRING_UTF16_LARGE, OVERFLOW_LENGTH));
    }

    /** StAX, character content, UTF-8: overflowing large length is rejected. */
    public void testStaxCiiUtf8LargeLengthOverflowRejected() throws Exception {
        assertStaxRejected(malformedCharacterContent(CII_UTF8_LARGE, OVERFLOW_LENGTH));
    }

    /**
     * DOM, character content, UTF-8: overflowing large length is rejected with a
     * proper IOException. This also guards that the message key used by the
     * check exists, so the check does not itself throw
     * {@link java.util.MissingResourceException}.
     */
    public void testDomCiiUtf8LargeLengthOverflowRejected() throws Exception {
        assertDomRejected(malformedCharacterContent(CII_UTF8_LARGE, OVERFLOW_LENGTH));
    }

    /** A raw negative length (-1) is rejected by the {@code length < 0} guard. */
    public void testNegativeLargeLengthRejected() throws Exception {
        assertSaxRejected(malformedCharacterContent(CII_UTF8_LARGE, NEGATIVE_LENGTH));
    }

    /**
     * An {@link java.io.InputStream} over a fixed byte array that records the
     * largest {@code len} ever requested via {@code read(byte[], off, len)}. The
     * decoder reads directly from the stream it is handed (it does its own
     * buffering — no wrapping {@code BufferedInputStream}), and the {@code len} it
     * requests equals the free space in the octet buffer it just allocated. So
     * the maximum {@code len} seen here is a direct, heap-independent probe of how
     * large a buffer the decoder allocated.
     */
    private static final class RecordingInputStream extends java.io.InputStream {
        private final byte[] data;
        private int pos;
        int maxLenRequested;

        RecordingInputStream(byte[] data) {
            this.data = data;
        }

        @Override
        public int read() {
            return pos < data.length ? (data[pos++] & 0xff) : -1;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (len > maxLenRequested) {
                maxLenRequested = len;
            }
            if (pos >= data.length) {
                return -1;
            }
            int n = Math.min(len, data.length - pos);
            System.arraycopy(data, pos, b, off, n);
            pos += n;
            return n;
        }
    }

    /**
     * Eager buffer sizing: a length that is large but a perfectly
     * valid positive int (~256 MB), well under {@code Integer.MAX_VALUE -
     * MEDIUM_LIMIT}, so the integer-overflow guard does <em>not</em> reject it.
     * Pre-fix, {@code ensureOctetBufferSize()} eagerly ran {@code new
     * byte[claimedLength]}, turning a tiny (~270-byte) document into a
     * multi-hundred-megabyte allocation — OOM on a small heap, or a huge
     * allocation on a large one, either way far more memory than the document needs.
     *
     * <p>This assertion is heap-independent: rather than relying on OOM (which
     * only fires on a small heap) it observes the largest read the decoder
     * requests, which equals the free space in the buffer it just allocated. A
     * truncated document claiming ~256 MB must drive only bounded reads before the
     * decoder bails at EOF. Pre-fix this probe sees a ~256 MB read (the eager
     * buffer); post-fix it stays in the KB range because the buffer grows
     * incrementally, capped at octets genuinely delivered.
     */
    public void testLargeNonOverflowingLengthDoesNotForceHugeAllocation() throws Exception {
        final int claimed = 0x0FFFFFFF; // 268,435,455 ≈ 256 MB — a valid positive int
        byte[] len = {
            (byte) (claimed >>> 24), (byte) (claimed >>> 16),
            (byte) (claimed >>> 8),  (byte) claimed
        };
        byte[] doc = malformedCharacterContent(CII_UTF8_LARGE, len);

        RecordingInputStream in = new RecordingInputStream(doc);
        boolean rejected = false;
        try {
            SAXDocumentParser parser = new SAXDocumentParser();
            parser.setContentHandler(new DefaultHandler());
            parser.parse(in);
            fail("expected the truncated malformed document to be rejected");
        } catch (OutOfMemoryError e) {
            fail("out-of-range length forced an out-of-memory allocation: " + e);
        } catch (Throwable expected) {
            // Any parser error (EOF / IOException) is a clean bail —
            // the point of this test is the buffer-size ceiling checked below.
            rejected = true;
        }

        assertTrue("truncated malformed document should have been rejected", rejected);
        assertTrue("decoder requested a read of " + in.maxLenRequested + " bytes for a "
                        + "truncated document claiming " + claimed + " bytes — the octet "
                        + "buffer was sized to the claimed length; buffer must grow with the octets actually read",
                in.maxLenRequested < 16 * 1024 * 1024);
    }

    /**
     * Control: a legitimate large-but-valid character content document (well
     * past the small/medium length thresholds, so it uses the large form) must
     * still parse cleanly and deliver the content intact. Guards against the
     * bounds check being too aggressive.
     */
    public void testValidLargeCharacterContentStillParses() throws Exception {
        final int n = 100_000;
        byte[] doc = validCharacterContentDocument(n);
        final StringBuilder received = new StringBuilder();
        SAXDocumentParser parser = new SAXDocumentParser();
        parser.setContentHandler(new DefaultHandler() {
            @Override
            public void characters(char[] ch, int start, int length) {
                received.append(ch, start, length);
            }
        });
        parser.parse(new ByteArrayInputStream(doc));
        assertEquals(n, received.length());
        for (int i = 0; i < received.length(); i++) {
            assertEquals('A', received.charAt(i));
        }
    }
}
