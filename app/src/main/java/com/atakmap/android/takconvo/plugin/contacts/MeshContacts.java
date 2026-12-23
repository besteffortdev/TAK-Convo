package com.atakmap.android.takconvo.plugin.contacts;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.atakmap.android.contact.Connector;
import com.atakmap.android.contact.Contact;
import com.atakmap.android.contact.Contacts;
import com.atakmap.android.contact.IndividualContact;
import com.atakmap.android.contact.XmppConnector;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.preference.AtakPreferences;
import com.atakmap.android.takconvo.plugin.Guard;
import com.atakmap.android.takconvo.plugin.R;
import com.atakmap.android.takconvo.plugin.xmpp.MeshMapping;
import com.atakmap.android.takconvo.plugin.xmpp.XmppEngine;
import com.atakmap.coremap.log.Log;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Gives the ATAK contacts that are radio mesh operators a {@link MeshConnector} to their chat
 * address, from the mesh contact feed: by CoT UID, else by a callsign only one operator has.
 * Never to a contact that advertises its own XMPP address. It becomes the contact's default once
 * per plugin load. Their markers get the chat address as xmppUsername, which lights the XMPP
 * button of the map's contact menu. Main thread, except the marker listener. See docs/12.
 */
public final class MeshContacts implements XmppEngine.Listener,
        Contacts.OnContactsChangedListener {

    private static final String TAG = "TakConvo.Mesh";
    /** Contacts change with every beacon: matched at most this often. */
    private static final long SYNC_DELAY_MS = 1000;
    /** The marker metadata ATAK's contact menu enables its XMPP button by. */
    private static final String XMPP_META = "xmppUsername";
    /** ATAK's preference, by contact UID: the connector type used last, its default. */
    private static final String DEFAULT_CONNECTOR_PREF = "contact.connector.default.";

    private final XmppEngine engine;
    private final SharedPreferences atakPreferences;
    private final String label;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean syncPending = new AtomicBoolean();
    private final Runnable syncTask = Guard.wrap(TAG, "match mesh operators to contacts",
            this::sync);
    /** Chat address by marker UID: read by the listener on ATAK's CoT thread. */
    private final Map<String, String> addresses = new ConcurrentHashMap<>();
    /** The markers listened to, by UID. */
    private final Map<String, MapItem> marked = new HashMap<>();
    /** The contacts given the default since the plugin loaded; what the user picks then stays. */
    private final Set<String> defaulted = new HashSet<>();
    private final MapItem.OnMetadataChangedListener keepAddress = this::restoreAddress;
    private boolean started;
    private int lastOperators = -1;
    private int lastMatched = -1;

    public MeshContacts(final Context plugin, final Context atak, final XmppEngine engine) {
        this.engine = engine;
        this.atakPreferences = AtakPreferences.getInstance(atak).getSharedPrefs();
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
        defaulted.clear();
        engine.removeListener(this);
        for (final String uid : new HashMap<>(marked).keySet()) {
            unmark(uid);
        }
        final Contacts contacts = Contacts.getInstance();
        if (contacts == null) {
            return;
        }
        contacts.removeListener(this);
        for (final Contact contact : contacts.getAllContacts()) {
            if (contact instanceof IndividualContact && ((IndividualContact) contact)
                    .getConnector(MeshConnector.CONNECTOR_TYPE) != null) {
                ((IndividualContact) contact).removeConnector(MeshConnector.CONNECTOR_TYPE);
            }
        }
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
        final Map<String, String> now = new HashMap<>();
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
            final String address = mesh.chatAddress(operator);
            now.put(contact.getUid(), address);
            if (defaulted.add(contact.getUid())) {
                makeDefault(atakPreferences, contact.getUid());
            }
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
        markMarkers(now);
        if (changes > 0) {
            contacts.updateTotalUnreadCount();
        }
        // counts only: who they are stays out of release logs
        final int operators = mesh.current().size();
        if (operators != lastOperators || now.size() != lastMatched) {
            lastOperators = operators;
            lastMatched = now.size();
            Log.i(TAG, operators + " mesh operators in the feed, " + now.size()
                    + " among the contacts");
        }
    }

    /**
     * ATAK prefers the connector used last to the one of highest priority: GeoChat, if it was
     * used before the feed knew the operator, though it can't reach one a TAK Server relays.
     */
    static void makeDefault(final SharedPreferences preferences, final String uid) {
        preferences.edit().putString(DEFAULT_CONNECTOR_PREF + uid, MeshConnector.CONNECTOR_TYPE)
                .apply();
    }

    /** Puts each operator's chat address on their marker, and takes it off the others. */
    private void markMarkers(final Map<String, String> now) {
        for (final String uid : new HashMap<>(marked).keySet()) {
            if (!now.containsKey(uid)) {
                unmark(uid);
            }
        }
        final MapView mapView = MapView.getMapView();
        if (mapView == null) {
            return;
        }
        for (final Map.Entry<String, String> entry : now.entrySet()) {
            final String uid = entry.getKey();
            final String address = entry.getValue();
            final String before = addresses.put(uid, address);
            final MapItem item = mapView.getRootGroup().deepFindUID(uid);
            final MapItem listened = marked.get(uid);
            if (listened != item) {
                if (listened != null) {
                    listened.removeOnMetadataChangedListener(XMPP_META, keepAddress);
                }
                if (item == null) {
                    // no marker yet: the next sync looks again
                    marked.remove(uid);
                    continue;
                }
                item.addOnMetadataChangedListener(XMPP_META, keepAddress);
                marked.put(uid, item);
            }
            final String shown = item.getMetaString(XMPP_META, null);
            if (shown == null || shown.equals(before)) {
                item.setMetaString(XMPP_META, address);
            }
        }
    }

    private void unmark(final String uid) {
        final String address = addresses.remove(uid);
        final MapItem item = marked.remove(uid);
        if (item == null) {
            return;
        }
        item.removeOnMetadataChangedListener(XMPP_META, keepAddress);
        if (address != null && address.equals(item.getMetaString(XMPP_META, null))) {
            item.removeMetaData(XMPP_META);
        }
    }

    /**
     * ATAK takes xmppUsername off the marker on every beacon without one: put it back at once,
     * before anyone opens the menu. A beacon with an address of its own keeps it. Any thread.
     */
    private void restoreAddress(final MapItem item, final String key) {
        final String address = addresses.get(item.getUID());
        if (address != null && item.getMetaString(XMPP_META, null) == null) {
            item.setMetaString(XMPP_META, address);
        }
    }
}
