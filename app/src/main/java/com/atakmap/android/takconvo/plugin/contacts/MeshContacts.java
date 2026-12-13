package com.atakmap.android.takconvo.plugin.contacts;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.atakmap.android.contact.Connector;
import com.atakmap.android.contact.Contact;
import com.atakmap.android.contact.Contacts;
import com.atakmap.android.contact.IndividualContact;
import com.atakmap.android.contact.XmppConnector;
import com.atakmap.android.takconvo.plugin.Guard;
import com.atakmap.android.takconvo.plugin.R;
import com.atakmap.android.takconvo.plugin.SensitiveLog;
import com.atakmap.android.takconvo.plugin.xmpp.MeshMapping;
import com.atakmap.android.takconvo.plugin.xmpp.XmppEngine;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Gives the ATAK contacts that are radio mesh operators a {@link MeshConnector} to their chat
 * address, from the mesh contact feed: by CoT UID, else by a callsign only one operator has.
 * Never to a contact that advertises its own XMPP address. Main thread. See docs/12.
 */
public final class MeshContacts implements XmppEngine.Listener,
        Contacts.OnContactsChangedListener {

    private static final String TAG = "TakConvo.Mesh";
    /** Contacts change with every beacon: matched at most this often. */
    private static final long SYNC_DELAY_MS = 1000;

    private final XmppEngine engine;
    private final String label;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean syncPending = new AtomicBoolean();
    private final Runnable syncTask = Guard.wrap(TAG, "match mesh operators to contacts",
            this::sync);
    /** UIDs of the contacts with our connector. */
    private Set<String> connected = new HashSet<>();
    private boolean started;

    public MeshContacts(final Context plugin, final XmppEngine engine) {
        this.engine = engine;
        this.label = plugin.getString(R.string.takconvo_mesh_connector_label);
    }

    public void start() {
        if (started) {
            return;
        }
        started = true;
        final Contacts contacts = Contacts.getInstance();
        if (contacts != null) {
            contacts.addListener(this);
        }
        engine.addListener(this);
        sync();
    }

    public void stop() {
        if (!started) {
            return;
        }
        started = false;
        handler.removeCallbacks(syncTask);
        syncPending.set(false);
        engine.removeListener(this);
        final Contacts contacts = Contacts.getInstance();
        if (contacts == null) {
            return;
        }
        contacts.removeListener(this);
        for (final String uid : connected) {
            final Contact contact = contacts.getContactByUuid(uid);
            if (contact instanceof IndividualContact && ((IndividualContact) contact)
                    .getConnector(MeshConnector.CONNECTOR_TYPE) != null) {
                ((IndividualContact) contact).removeConnector(MeshConnector.CONNECTOR_TYPE);
            }
        }
        connected = new HashSet<>();
        contacts.updateTotalUnreadCount();
    }

    @Override
    public void onXmppStateChanged() {
        schedule();
    }

    /** Any thread. */
    @Override
    public void onContactsSizeChange(final Contacts contacts) {
        schedule();
    }

    /** Any thread; also for our own connector changes, which then find nothing to do. */
    @Override
    public void onContactChanged(final String uid) {
        schedule();
    }

    private void schedule() {
        if (syncPending.compareAndSet(false, true)) {
            handler.postDelayed(syncTask, SYNC_DELAY_MS);
        }
    }

    private void sync() {
        syncPending.set(false);
        final Contacts contacts = Contacts.getInstance();
        if (!started || contacts == null) {
            return;
        }
        final MeshMapping.Snapshot mesh = engine.getMeshContacts();
        final Set<String> now = new HashSet<>();
        int changes = 0;
        for (final Contact contact : contacts.getAllContacts()) {
            if (!(contact instanceof IndividualContact)) {
                continue;
            }
            final IndividualContact individual = (IndividualContact) contact;
            final Connector current = individual.getConnector(MeshConnector.CONNECTOR_TYPE);
            // its own address wins, and the address applied follows the feed
            final MeshMapping.Operator operator =
                    individual.hasConnector(XmppConnector.CONNECTOR_TYPE) ? null
                            : mesh.match(contact.getUid(), contact.getName());
            if (operator == null) {
                if (current != null) {
                    individual.removeConnector(MeshConnector.CONNECTOR_TYPE);
                    changes++;
                }
                continue;
            }
            now.add(contact.getUid());
            final String address = mesh.chatAddress(operator);
            if (current instanceof MeshConnector
                    && ((MeshConnector) current).isSame(address, operator.jid)) {
                continue;
            }
            if (current != null) {
                individual.removeConnector(MeshConnector.CONNECTOR_TYPE);
            }
            individual.addConnector(new MeshConnector(address, operator.jid, label));
            changes++;
        }
        connected = now;
        if (changes > 0) {
            SensitiveLog.d(TAG, changes + " mesh connector changes, " + now.size()
                    + " operators among the contacts");
            contacts.updateTotalUnreadCount();
        }
    }
}
