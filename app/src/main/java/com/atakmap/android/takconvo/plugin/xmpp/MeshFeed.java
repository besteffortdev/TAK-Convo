package com.atakmap.android.takconvo.plugin.xmpp;

import android.content.Context;
import android.os.Handler;

import androidx.annotation.Nullable;

import com.atakmap.android.takconvo.plugin.Guard;
import com.atakmap.android.takconvo.plugin.SensitiveLog;
import com.atakmap.android.takconvo.plugin.config.PrivateFiles;
import com.atakmap.coremap.log.Log;

import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.utils.TakConvoCompat;
import eu.siacs.conversations.xml.Element;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.XmppConnection;

import im.conversations.android.xmpp.model.stanza.Iq;

import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Follows the SAMessage plugin's mesh contact feed: finds its component, subscribes, takes its
 * pushes and keeps {@link MeshMapping} on disk. As {@link TakConvoCompat.Mesh} it keeps each
 * operator's chat under their stable chat address. See docs/12.
 */
final class MeshFeed implements TakConvoCompat.Mesh {

    private static final String TAG = "TakConvo.Mesh";
    static final String NAMESPACE = "urn:x-samessage:mesh-contacts:0";
    private static final String DISCO_ITEMS = "http://jabber.org/protocol/disco#items";
    private static final String DISCO_INFO = "http://jabber.org/protocol/disco#info";
    /** The component's name in the server's service list, asked first. */
    private static final String COMPONENT_NAME = "ATAK mesh contacts";
    /** {@link PrivateFiles} name of the stored state. */
    private static final String FILE = "mesh_contacts";
    /** A plugin restart on the server drops subscriptions without a word. */
    private static final long CATCH_UP_MS = TimeUnit.MINUTES.toMillis(15);
    /** Two sessions' start times differ by more; one session's drifts with the clock. */
    private static final long NEW_SESSION_MS = 1000;

    private final Context atakContext;
    private final Handler mainHandler;
    private final Supplier<Account> currentAccount;
    /** Tells the engine's listeners; any thread. */
    private final Runnable onChanged;
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "TakConvo.Mesh"));
    private final Runnable catchUpTask = Guard.wrap(TAG, "catch up with the mesh contacts",
            this::scheduledCatchUp);
    private volatile MeshMapping.Snapshot snapshot = MeshMapping.Snapshot.EMPTY;
    /** Main thread: when the account's session began, to tell a new one. */
    private long session;

    // worker thread
    private MeshMapping state = new MeshMapping();
    /** The account connected last; answers for another are dropped. */
    @Nullable
    private Account account;
    /** Refused to this user until the next connection. */
    private boolean forbidden;
    /** Too many subscribers: asks for changes instead. */
    private boolean polling;

    MeshFeed(final Context atakContext, final Handler mainHandler,
            final Supplier<Account> currentAccount, final Runnable onChanged) {
        this.atakContext = atakContext;
        this.mainHandler = mainHandler;
        this.currentAccount = currentAccount;
        this.onChanged = onChanged;
    }

    void start() {
        post(this::load);
    }

    void stop() {
        mainHandler.removeCallbacks(catchUpTask);
        worker.shutdownNow();
    }

    /** The feed, for any thread. */
    MeshMapping.Snapshot snapshot() {
        return snapshot;
    }

    /** Subscribes on each new session of the account; main thread, on every change. */
    void sync() {
        final Account online = currentAccount.get();
        final XmppConnection connection = online == null ? null : online.getXmppConnection();
        if (connection == null || !online.isOnlineAndConnected()) {
            return;
        }
        // a resumed session keeps its subscription and gets the pushes it missed
        final long started = connection.getLastSessionEstablished();
        if (Math.abs(started - session) <= NEW_SESSION_MS) {
            return;
        }
        session = started;
        mainHandler.removeCallbacks(catchUpTask);
        mainHandler.postDelayed(catchUpTask, CATCH_UP_MS);
        post(() -> connected(online));
    }

    private void scheduledCatchUp() {
        mainHandler.postDelayed(catchUpTask, CATCH_UP_MS);
        final Account online = currentAccount.get();
        if (online != null && online.isOnlineAndConnected()) {
            post(() -> catchUp(online));
        }
    }

    private void load() {
        try {
            state = MeshMapping.fromJson(PrivateFiles.read(atakContext, FILE));
        } catch (final JSONException e) {
            Log.w(TAG, "unable to read the stored mesh contacts, starting over", e);
            state = new MeshMapping();
        }
        state.takeDirty();
        publish();
    }

    private void connected(final Account connectedAccount) {
        account = connectedAccount;
        forbidden = false;
        polling = false;
        final String key = key(connectedAccount);
        if (!key.equals(state.account())) {
            state.reset(key);
            publish();
        }
        if (state.component() == null || state.rediscover()) {
            discover(connectedAccount);
        } else {
            request(connectedAccount);
        }
    }

    private void catchUp(final Account online) {
        if (online == account && !forbidden && state.component() != null
                && !state.rediscover()) {
            request(online);
        }
    }

    private void discover(final Account forAccount) {
        final Iq items = new Iq(Iq.Type.GET);
        items.setTo(forAccount.getDomain());
        items.addChild("query", DISCO_ITEMS);
        send(forAccount, items, response -> {
            if (response.getType() == Iq.Type.TIMEOUT || forAccount != account) {
                // disconnected, or another account since: the next connection looks again
                return;
            }
            final Element query = response.getType() == Iq.Type.RESULT
                    ? response.findChild("query", DISCO_ITEMS) : null;
            final List<String> candidates = new ArrayList<>();
            if (query != null) {
                for (final Element item : query.getChildren()) {
                    final String jid = item.getAttribute("jid");
                    if (!"item".equals(item.getName()) || jid == null) {
                        continue;
                    }
                    if (COMPONENT_NAME.equals(item.getAttribute("name"))) {
                        candidates.add(0, jid);
                    } else {
                        candidates.add(jid);
                    }
                }
            }
            probe(forAccount, candidates, 0);
        });
    }

    /** Asks the services one at a time, the named one first, until one is the feed. */
    private void probe(final Account forAccount, final List<String> candidates,
            final int index) {
        if (index >= candidates.size()) {
            Log.i(TAG, "no mesh contact feed for this account");
            if (state.feedGone()) {
                publish();
            }
            save();
            return;
        }
        final String candidate = candidates.get(index);
        final Iq info = new Iq(Iq.Type.GET);
        try {
            info.setTo(Jid.of(candidate));
        } catch (final IllegalArgumentException e) {
            probe(forAccount, candidates, index + 1);
            return;
        }
        info.addChild("query", DISCO_INFO);
        send(forAccount, info, response -> {
            if (response.getType() == Iq.Type.TIMEOUT || forAccount != account) {
                return;
            }
            final Element query = response.getType() == Iq.Type.RESULT
                    ? response.findChild("query", DISCO_INFO) : null;
            if (query != null && isFeed(query)) {
                Log.i(TAG, "mesh contact feed at " + candidate);
                state.setComponent(candidate);
                save();
                publish();
                request(forAccount);
            } else {
                probe(forAccount, candidates, index + 1);
            }
        });
    }

    /** Listed only when the feed is on and this user may use it. */
    private static boolean isFeed(final Element query) {
        boolean gateway = false;
        boolean feature = false;
        for (final Element child : query.getChildren()) {
            if ("identity".equals(child.getName())) {
                gateway |= "gateway".equals(child.getAttribute("category"))
                        && "atak".equals(child.getAttribute("type"));
            } else if ("feature".equals(child.getName())) {
                feature |= NAMESPACE.equals(child.getAttribute("var"));
            }
        }
        return gateway && feature;
    }

    /** Subscribes, or asks once when subscribing was refused for load, from our version. */
    private void request(final Account forAccount) {
        final Jid component;
        try {
            component = Jid.of(state.component());
        } catch (final IllegalArgumentException e) {
            Log.w(TAG, "the stored mesh component is not an address, looking again", e);
            discover(forAccount);
            return;
        }
        final Iq iq = new Iq(polling ? Iq.Type.GET : Iq.Type.SET);
        iq.setTo(component);
        final Element request = iq.addChild(polling ? "contacts" : "subscribe", NAMESPACE);
        if (state.ver() != null) {
            request.setAttribute("ver", state.ver());
        }
        state.requestSent();
        send(forAccount, iq, response -> answered(forAccount, response));
    }

    private void answered(final Account forAccount, final Iq response) {
        if (forAccount != account) {
            return;
        }
        if (response.getType() == Iq.Type.RESULT) {
            final MeshMapping.Batch batch = parse(response.findChild("contacts", NAMESPACE));
            if (batch == null) {
                Log.w(TAG, "unreadable mesh contacts answer");
                changed(state.requestFailed());
            } else {
                SensitiveLog.d(TAG, "mesh contacts: " + batch);
                changed(state.answer(batch));
            }
        } else if (response.getType() == Iq.Type.ERROR) {
            changed(state.requestFailed());
            refused(forAccount, response.getErrorCondition());
        } else {
            // e.g. disconnected; the next session or catch-up asks again
            Log.d(TAG, "no answer from the mesh contact feed");
            changed(state.requestFailed());
        }
    }

    private void refused(final Account forAccount, @Nullable final String condition) {
        Log.i(TAG, "mesh contact feed refused: " + condition);
        if ("service-unavailable".equals(condition)) {
            // switched off: look for it on the next connection
            state.setRediscover();
            save();
        } else if ("remote-server-not-found".equals(condition)
                || "item-not-found".equals(condition)) {
            // the component moved to another subdomain
            state.setRediscover();
            discover(forAccount);
        } else if ("forbidden".equals(condition)) {
            forbidden = true;
        } else if ("resource-constraint".equals(condition) && !polling) {
            polling = true;
            request(forAccount);
        }
    }

    @Override
    public boolean push(final Account pushedTo, final Iq packet) {
        final MeshMapping.Snapshot s = snapshot;
        final Jid from = packet.getFrom();
        final Element contacts = packet.findChild("contacts", NAMESPACE);
        if (contacts == null || from == null || s.component() == null
                || !s.component().equalsIgnoreCase(from.toString()) || !s.isFor(key(pushedTo))) {
            return false;
        }
        final MeshMapping.Batch batch = parse(contacts);
        if (batch == null) {
            // still answered: an error would unsubscribe us
            Log.w(TAG, "unreadable mesh contacts push");
        } else {
            post(() -> pushed(batch));
        }
        return true;
    }

    private void pushed(final MeshMapping.Batch batch) {
        SensitiveLog.d(TAG, "mesh contacts pushed: " + batch);
        changed(state.push(batch));
    }

    private void changed(final MeshMapping.Outcome outcome) {
        if (outcome == MeshMapping.Outcome.CHANGED) {
            publish();
        } else if (outcome == MeshMapping.Outcome.GAP && account != null) {
            Log.d(TAG, "mesh contacts push from past our version, catching up");
            request(account);
        }
        save();
    }

    @Nullable
    private static MeshMapping.Batch parse(@Nullable final Element contacts) {
        if (contacts == null) {
            return null;
        }
        final List<MeshMapping.Operator> operators = new ArrayList<>();
        for (final Element c : contacts.getChildren()) {
            if (!"contact".equals(c.getName())) {
                continue;
            }
            final MeshMapping.Operator operator = MeshMapping.Operator.of(c.getAttribute("uid"),
                    c.getAttribute("jid"), c.getAttribute("resource"),
                    c.getAttribute("status"), c.getAttribute("callsign"),
                    c.getAttribute("team"), c.getAttribute("role"),
                    c.getAttribute("last-seen"));
            if (operator == null) {
                Log.w(TAG, "skipping an unreadable mesh contact");
            } else {
                operators.add(operator);
            }
        }
        return MeshMapping.Batch.of(contacts.getAttribute("ver"),
                contacts.getAttribute("since"), contacts.getAttribute("bridge-uid-prefix"),
                operators);
    }

    private void send(final Account forAccount, final Iq iq, final Consumer<Iq> callback) {
        final XmppConnection connection = forAccount.getXmppConnection();
        if (connection == null) {
            callback.accept(Iq.TIMEOUT);
            return;
        }
        // answers come on the connection's reader thread
        connection.sendIqPacket(iq, response -> post(() -> callback.accept(response)), false);
    }

    private void save() {
        if (!state.takeDirty()) {
            return;
        }
        try {
            PrivateFiles.write(atakContext, FILE, state.toJson());
        } catch (final JSONException e) {
            Log.w(TAG, "unable to store the mesh contacts", e);
        }
    }

    private void publish() {
        snapshot = state.snapshot();
        onChanged.run();
    }

    private void post(final Runnable task) {
        try {
            worker.execute(Guard.wrap(TAG, "follow the mesh contact feed", task));
        } catch (final RejectedExecutionException e) {
            // stopped
            Log.d(TAG, "mesh contact feed stopped, dropping work");
        }
    }

    static String key(final Account a) {
        return a.getJid().asBareJid().toString().toLowerCase(Locale.ROOT);
    }

    @Override
    @Nullable
    public Jid chatAddress(@Nullable final Jid address) {
        if (address == null) {
            return null;
        }
        return jid(snapshot.chatAddressOf(address.getLocal(), address.getDomain().toString(),
                address.getResource()));
    }

    @Override
    @Nullable
    public Jid destination(@Nullable final Jid chatAddress) {
        if (chatAddress == null || chatAddress.getResource() != null) {
            return null;
        }
        return jid(snapshot.destination(chatAddress.getLocal(),
                chatAddress.getDomain().toString()));
    }

    @Override
    @Nullable
    public String name(final Jid chatAddress) {
        return snapshot.name(chatAddress.getLocal(), chatAddress.getDomain().toString());
    }

    @Nullable
    private static Jid jid(@Nullable final String address) {
        if (address == null) {
            return null;
        }
        try {
            return Jid.of(address);
        } catch (final IllegalArgumentException e) {
            SensitiveLog.d(TAG, "not an address: " + address);
            return null;
        }
    }
}
