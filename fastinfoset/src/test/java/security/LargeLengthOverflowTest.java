/*
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS HEADER.
 *
 * Copyright (c) 2026 Contributors to the Eclipse Foundation. All rights reserved.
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

package security;

import com.sun.xml.fastinfoset.EncodingConstants;
import com.sun.xml.fastinfoset.QualifiedName;
import com.sun.xml.fastinfoset.dom.DOMDocumentParser;
import com.sun.xml.fastinfoset.sax.AttributesHolder;
import com.sun.xml.fastinfoset.sax.SAXDocumentParser;
import com.sun.xml.fastinfoset.sax.SAXDocumentSerializer;
import com.sun.xml.fastinfoset.stax.StAXDocumentParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.stream.XMLStreamException;
import junit.framework.TestCase;
import org.jvnet.fastinfoset.FastInfosetException;
import org.w3c.dom.Document;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Regression tests for integer overflow / unbounded
 * allocation via an attacker-controlled length in the Fast Infoset
 * {@code *_LARGE_LENGTH} decode branches.
 *
 * <p>Each of the {@code *_LARGE_LENGTH} decode paths reads a 4-byte length,
 * adds a fixed {@code MEDIUM_LIMIT} offset, and uses the result to size an
 * octet/char buffer. Before the fix, a length near {@link Integer#MAX_VALUE}
 * (or a negative one) overflowed to a negative buffer size or forced a
 * multi-gigabyte allocation, surfacing as {@link NegativeArraySizeException} or
 * {@link OutOfMemoryError} — both unchecked, and a denial-of-service vector for
 * a decoder fed hostile input.
 *
 * <p>The fix rejects out-of-range lengths with a checked
 * {@link FastInfosetException}. These tests assert that a hostile length is
 * always rejected with a <em>checked</em> parser exception rather than an
 * {@link Error} or an unchecked runtime exception, across the SAX, StAX and DOM
 * parsers and across both the character-content (CII) and attribute-value
 * (NISTRING), UTF-8 and UTF-16 encodings. A final control test proves the guard
 * does not reject legitimate large-but-valid content.
 */
public class LargeLengthOverflowTest extends TestCase {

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
     * Build a hostile document: take a valid document prefix up to and
     * including the routing flag byte, overwrite the flag with {@code flag},
     * append the malicious 4-byte length, and truncate there. The decoder
     * throws on the length before any content octet is read, so no trailing
     * content is required.
     */
    private static byte[] hostileDocument(byte[] validDoc, int naturalFlag,
            int flag, byte[] maliciousLength) {
        int flagIdx = indexOfFlag(validDoc, naturalFlag);
        byte[] out = new byte[flagIdx + 1 + maliciousLength.length];
        System.arraycopy(validDoc, 0, out, 0, flagIdx + 1);
        out[flagIdx] = (byte) flag;
        System.arraycopy(maliciousLength, 0, out, flagIdx + 1, maliciousLength.length);
        return out;
    }

    private static byte[] hostileCharacterContent(int flag, byte[] maliciousLength)
            throws Exception {
        return hostileDocument(validCharacterContentDocument(259),
                CII_UTF8_LARGE, flag, maliciousLength);
    }

    private static byte[] hostileAttribute(int flag, byte[] maliciousLength)
            throws Exception {
        return hostileDocument(validAttributeDocument(300),
                NISTRING_UTF8_LARGE, flag, maliciousLength);
    }

    // --- assertion helpers -------------------------------------------------

    /** Assert SAX parsing rejects {@code doc} with a checked FastInfosetException. */
    private static void assertSaxRejected(byte[] doc) {
        SAXDocumentParser parser = new SAXDocumentParser();
        parser.setContentHandler(new DefaultHandler());
        try {
            parser.parse(new ByteArrayInputStream(doc));
            fail("expected FastInfosetException for a hostile large length");
        } catch (FastInfosetException expected) {
            // correct: hostile length rejected cleanly
        } catch (NegativeArraySizeException | OutOfMemoryError e) {
            fail("hostile length was not bounds-checked: " + e);
        } catch (Exception other) {
            fail("expected FastInfosetException but got " + other);
        }
    }

    /** Assert DOM parsing rejects {@code doc} with a checked FastInfosetException. */
    private static void assertDomRejected(byte[] doc) throws Exception {
        Document d = DocumentBuilderFactory.newInstance()
                .newDocumentBuilder().newDocument();
        DOMDocumentParser parser = new DOMDocumentParser();
        try {
            parser.parse(d, new ByteArrayInputStream(doc));
            fail("expected FastInfosetException for a hostile large length");
        } catch (FastInfosetException expected) {
            // correct
        } catch (NegativeArraySizeException | OutOfMemoryError e) {
            fail("hostile length was not bounds-checked: " + e);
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
            fail("expected the hostile large length to be rejected");
        } catch (XMLStreamException expected) {
            assertTrue("XMLStreamException should wrap a FastInfosetException, was: "
                            + expected.getCause(),
                    expected.getCause() instanceof FastInfosetException);
        } catch (NegativeArraySizeException | OutOfMemoryError e) {
            fail("hostile length was not bounds-checked: " + e);
        }
    }

    // --- tests -------------------------------------------------------------

    /** SAX, character content, UTF-8: overflowing large length is rejected. */
    public void testSaxCiiUtf8LargeLengthOverflowRejected() throws Exception {
        assertSaxRejected(hostileCharacterContent(CII_UTF8_LARGE, OVERFLOW_LENGTH));
    }

    /** SAX, character content, UTF-16: overflowing large length is rejected. */
    public void testSaxCiiUtf16LargeLengthOverflowRejected() throws Exception {
        assertSaxRejected(hostileCharacterContent(CII_UTF16_LARGE, OVERFLOW_LENGTH));
    }

    /** SAX, attribute value, UTF-8: overflowing large length is rejected. */
    public void testSaxNistringUtf8LargeLengthOverflowRejected() throws Exception {
        assertSaxRejected(hostileAttribute(NISTRING_UTF8_LARGE, OVERFLOW_LENGTH));
    }

    /** SAX, attribute value, UTF-16: overflowing large length is rejected. */
    public void testSaxNistringUtf16LargeLengthOverflowRejected() throws Exception {
        assertSaxRejected(hostileAttribute(NISTRING_UTF16_LARGE, OVERFLOW_LENGTH));
    }

    /** StAX, character content, UTF-8: overflowing large length is rejected. */
    public void testStaxCiiUtf8LargeLengthOverflowRejected() throws Exception {
        assertStaxRejected(hostileCharacterContent(CII_UTF8_LARGE, OVERFLOW_LENGTH));
    }

    /**
     * DOM, character content, UTF-8: overflowing large length is rejected with a
     * proper FastInfosetException. This path references the
     * {@code message.decodingCharacterString} bundle key, which was missing —
     * this test also guards that the key exists so the guard does not itself
     * throw {@link java.util.MissingResourceException}.
     */
    public void testDomCiiUtf8LargeLengthOverflowRejected() throws Exception {
        assertDomRejected(hostileCharacterContent(CII_UTF8_LARGE, OVERFLOW_LENGTH));
    }

    /** A raw negative length (-1) is rejected by the {@code length < 0} guard. */
    public void testNegativeLargeLengthRejected() throws Exception {
        assertSaxRejected(hostileCharacterContent(CII_UTF8_LARGE, NEGATIVE_LENGTH));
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
     * The core unbounded-allocation DoS: a length that is large but a perfectly
     * valid positive int (~256 MB), well under {@code Integer.MAX_VALUE -
     * MEDIUM_LIMIT}, so the integer-overflow guard does <em>not</em> reject it.
     * Pre-fix, {@code ensureOctetBufferSize()} eagerly ran {@code new
     * byte[claimedLength]}, turning a tiny (~270-byte) document into a
     * multi-hundred-megabyte allocation — OOM on a small heap, or a huge
     * allocation on a large one, either way a denial of service.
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
        byte[] doc = hostileCharacterContent(CII_UTF8_LARGE, len);

        RecordingInputStream in = new RecordingInputStream(doc);
        boolean rejected = false;
        try {
            SAXDocumentParser parser = new SAXDocumentParser();
            parser.setContentHandler(new DefaultHandler());
            parser.parse(in);
            fail("expected the truncated hostile document to be rejected");
        } catch (OutOfMemoryError e) {
            fail("hostile length forced an out-of-memory allocation: " + e);
        } catch (Throwable expected) {
            // Any parser error (EOF / FastInfosetException) is a clean bail —
            // the point of this test is the buffer-size ceiling checked below.
            rejected = true;
        }

        assertTrue("truncated hostile document should have been rejected", rejected);
        assertTrue("decoder requested a read of " + in.maxLenRequested + " bytes for a "
                        + "truncated document claiming " + claimed + " bytes — the octet "
                        + "buffer was sized to the claimed length; unbounded-allocation DoS not closed",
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
