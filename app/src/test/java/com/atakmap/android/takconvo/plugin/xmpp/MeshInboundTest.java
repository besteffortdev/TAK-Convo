package com.atakmap.android.takconvo.plugin.xmpp;

import static org.junit.Assert.assertEquals;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.utils.TakConvoCompat;
import eu.siacs.conversations.xml.Element;
import eu.siacs.conversations.xmpp.Jid;
import im.conversations.android.xmpp.model.stanza.Iq;
import im.conversations.android.xmpp.model.stanza.Message;

/** The fork's hooks that give mesh operators their chat addresses, on stanzas as parsed. */
public class MeshInboundTest {

    private static final String WIRE = "blazer@mesh.example.org";
    private static final String CHAT = "3f2a9c1d@mesh.example.org";
    private static final String ME = "me@example.org";

    @Before
    public void setUp() {
        TakConvoCompat.EMBEDDED = true;
        TakConvoCompat.MESH = new TakConvoCompat.Mesh() {
            @Override
            public boolean push(final Account account, final Iq packet) {
                return false;
            }

            @Override
            public Jid chatAddress(final Jid address) {
                return address != null && WIRE.equals(address.asBareJid().toString())
                        ? Jid.of(CHAT) : null;
            }

            @Override
            public Jid destination(final Jid chatAddress) {
                return chatAddress != null && CHAT.equals(chatAddress.toString())
                        ? Jid.of(WIRE) : null;
            }

            @Override
            public String name(final Jid chatAddress) {
                return null;
            }
        };
    }

    @After
    public void tearDown() {
        TakConvoCompat.MESH = null;
        TakConvoCompat.EMBEDDED = false;
    }

    /** Like XmlReader: attributes of a received stanza can't be written. */
    private static <T extends Element> T parsed(final T element, final String from,
            final String to) {
        final Map<String, String> attributes = new HashMap<>();
        attributes.put("from", from);
        attributes.put("to", to);
        element.setAttributes(Collections.unmodifiableMap(attributes));
        return element;
    }

    @Test
    public void messageFromAnOperatorGetsTheChatAddress() {
        final Message message = parsed(new Message(), WIRE, ME + "/res");
        TakConvoCompat.meshInbound(message);
        assertEquals(CHAT, message.getFrom().toString());
        assertEquals(ME + "/res", message.getTo().toString());
    }

    @Test
    public void carbonOfMessageToAnOperatorGetsTheChatAddress() {
        final Message sent = parsed(new Message(), ME + "/other", WIRE);
        final Message carbon = parsed(new Message(), ME, ME + "/res");
        carbon.addChild("sent", "urn:xmpp:carbons:2")
                .addChild("forwarded", "urn:xmpp:forward:0")
                .addChild(sent);
        TakConvoCompat.meshInbound(carbon);
        assertEquals(CHAT, sent.getTo().toString());
        assertEquals(ME, carbon.getFrom().toString());
    }

    @Test
    public void otherMessagesAreLeftAlone() {
        final Message message = parsed(new Message(), "someone@example.org", ME);
        TakConvoCompat.meshInbound(message);
        assertEquals("someone@example.org", message.getFrom().toString());
    }

    @Test
    public void outgoingMessageGoesToTheWireAddress() {
        final Message message = parsed(new Message(), ME, CHAT);
        TakConvoCompat.meshOutbound(message);
        assertEquals(WIRE, message.getTo().toString());
    }
}
