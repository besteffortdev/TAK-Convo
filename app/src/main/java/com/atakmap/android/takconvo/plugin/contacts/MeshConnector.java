package com.atakmap.android.takconvo.plugin.contacts;

import com.atakmap.android.contact.Connector;
import com.atakmap.android.contact.XmppConnector;

/**
 * How a radio mesh operator's ATAK contact is chatted with over XMPP: the address is the
 * operator's chat address. A type of its own, as ATAK removes the XMPP connector of a contact
 * whose beacon has no XMPP address. See docs/12.
 */
public final class MeshConnector extends Connector {

    public static final String CONNECTOR_TYPE = "connector.takconvo.mesh";
    /** XmppConnector's: above GeoChat, which can't reach an operator ATAK relays. */
    private static final int PRIORITY = 2;

    private final String chatAddress;
    /** The operator's current address, which follows the callsign. */
    private final String shown;
    private final String label;

    MeshConnector(final String chatAddress, final String shown, final String label) {
        this.chatAddress = chatAddress;
        this.shown = shown;
        this.label = label;
    }

    boolean isSame(final String address, final String jid) {
        return chatAddress.equals(address) && shown.equals(jid);
    }

    @Override
    public String getConnectionString() {
        return chatAddress;
    }

    @Override
    public String getConnectionDisplayString() {
        return shown;
    }

    @Override
    public String getConnectionType() {
        return CONNECTOR_TYPE;
    }

    @Override
    public String getConnectionLabel() {
        return label;
    }

    @Override
    public String getIconUri() {
        return XmppConnector.GetIconUri();
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }
}
