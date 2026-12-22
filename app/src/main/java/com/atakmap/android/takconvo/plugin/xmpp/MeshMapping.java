package com.atakmap.android.takconvo.plugin.xmpp;

import androidx.annotation.Nullable;

import com.google.common.base.Strings;
import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ListMultimap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * The mesh contact feed as this device knows it: the operators by CoT UID and the feed's
 * version, kept in step with answers and pushes, and stored with the component and account they
 * belong to. Not thread-safe: {@link MeshFeed}'s thread only; others read a {@link Snapshot}.
 * See docs/12.
 */
public final class MeshMapping {

    public static final String STATUS_ON_AIR = "on-air";
    public static final String STATUS_OFF_AIR = "off-air";
    public static final String STATUS_REMOVED = "removed";
    /** The bridge's UID prefix when the feed doesn't give one (before SAMessage 0.5.3). */
    static final String DEFAULT_BRIDGE_UID_PREFIX = "OPENFIRE.";
    /** Operators remembered after their removal, to name their chats. */
    static final int MAX_KNOWN = 5000;
    /** Pushes held while an answer is awaited; past this a gap is caught up instead. */
    static final int MAX_BUFFERED = 200;

    /** One {@code <contact/>}: an operator's whole current state. */
    public static final class Operator {
        public final String uid;
        /** Bare address, lower case; follows the callsign. */
        public final String jid;
        /** Hash of the UID, lower case; never changes. */
        public final String resource;
        public final String status;
        @Nullable
        public final String callsign;
        @Nullable
        public final String team;
        @Nullable
        public final String role;
        @Nullable
        public final String lastSeen;

        private Operator(final String uid, final String jid, final String resource,
                final String status, @Nullable final String callsign,
                @Nullable final String team, @Nullable final String role,
                @Nullable final String lastSeen) {
            this.uid = uid;
            this.jid = jid;
            this.resource = resource;
            this.status = status;
            this.callsign = callsign;
            this.team = team;
            this.role = role;
            this.lastSeen = lastSeen;
        }

        /** An operator from a {@code <contact/>}'s attributes, or null if they're unusable. */
        @Nullable
        public static Operator of(final String uid, final String jid, final String resource,
                final String status, @Nullable final String callsign,
                @Nullable final String team, @Nullable final String role,
                @Nullable final String lastSeen) {
            if (Strings.isNullOrEmpty(uid) || Strings.isNullOrEmpty(jid)
                    || Strings.isNullOrEmpty(resource) || !isStatus(status)
                    || jid.indexOf('@') <= 0 || jid.indexOf('/') >= 0
                    || resource.indexOf('@') >= 0 || resource.indexOf('/') >= 0) {
                return null;
            }
            return new Operator(uid, jid.toLowerCase(Locale.ROOT),
                    resource.toLowerCase(Locale.ROOT), status, Strings.emptyToNull(callsign),
                    Strings.emptyToNull(team), Strings.emptyToNull(role),
                    Strings.emptyToNull(lastSeen));
        }

        public boolean isRemoved() {
            return STATUS_REMOVED.equals(status);
        }

        public boolean isOnAir() {
            return STATUS_ON_AIR.equals(status);
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject().put("uid", uid).put("jid", jid).put("resource", resource)
                    .put("status", status).putOpt("callsign", callsign).putOpt("team", team)
                    .putOpt("role", role).putOpt("lastSeen", lastSeen);
        }

        @Nullable
        static Operator fromJson(final JSONObject o) {
            return of(o.optString("uid"), o.optString("jid"), o.optString("resource"),
                    o.optString("status"), o.optString("callsign"), o.optString("team"),
                    o.optString("role"), o.optString("lastSeen"));
        }

        @Override
        public boolean equals(final Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Operator)) {
                return false;
            }
            final Operator other = (Operator) o;
            return uid.equals(other.uid) && jid.equals(other.jid)
                    && resource.equals(other.resource) && status.equals(other.status)
                    && Objects.equals(callsign, other.callsign)
                    && Objects.equals(team, other.team) && Objects.equals(role, other.role)
                    && Objects.equals(lastSeen, other.lastSeen);
        }

        @Override
        public int hashCode() {
            return Objects.hash(uid, jid, resource, status, callsign, team, role, lastSeen);
        }

        @Override
        public String toString() {
            return uid + " " + jid + "/" + resource + " " + status;
        }
    }

    /** A {@code <contacts/>}: the complete list when {@link #since} is null. */
    public static final class Batch {
        final String ver;
        @Nullable
        final String since;
        final String bridgeUidPrefix;
        final List<Operator> contacts;

        /** A batch, or null if a version isn't a 64-bit integer. */
        @Nullable
        public static Batch of(final String ver, @Nullable final String since,
                @Nullable final String bridgeUidPrefix, final List<Operator> contacts) {
            if (!isVersion(ver) || since != null && !isVersion(since)) {
                return null;
            }
            return new Batch(ver, since, prefixOrDefault(bridgeUidPrefix), contacts);
        }

        private Batch(final String ver, @Nullable final String since,
                final String bridgeUidPrefix, final List<Operator> contacts) {
            this.ver = ver;
            this.since = since;
            this.bridgeUidPrefix = bridgeUidPrefix;
            this.contacts = Collections.unmodifiableList(new ArrayList<>(contacts));
        }

        @Override
        public String toString() {
            return contacts.size() + " contacts, " + (since == null ? "complete" : "since " + since)
                    + ", ver " + ver;
        }
    }

    /** What an answer or a push did. */
    public enum Outcome {
        UNCHANGED, CHANGED,
        /** A push came from past the version we have: catch up. */
        GAP
    }

    @Nullable
    private String account;
    @Nullable
    private String component;
    /** The component stopped answering as one: look for the feed on the next connection. */
    private boolean rediscover;
    /** Stored and sent as received; compared as an unsigned 64-bit integer. */
    @Nullable
    private String ver;
    /** Starts the UIDs of the XMPP users the bridge announces on the mesh, never operators. */
    private String bridgeUidPrefix = DEFAULT_BRIDGE_UID_PREFIX;
    private final Map<String, Operator> byUid = new LinkedHashMap<>();
    /** The last state of every operator seen, removed ones too, by resource. */
    private final LinkedHashMap<String, Operator> known = new LinkedHashMap<>();
    /** Requests sent and not answered; pushes wait for their answers. */
    private int pending;
    private final List<Batch> buffer = new ArrayList<>();
    /** Changed since last stored. */
    private boolean dirty;

    @Nullable
    public String account() {
        return account;
    }

    @Nullable
    public String component() {
        return component;
    }

    public boolean rediscover() {
        return rediscover;
    }

    @Nullable
    public String ver() {
        return ver;
    }

    /** Starts over for another account. */
    public void reset(final String newAccount) {
        account = newAccount;
        component = null;
        rediscover = false;
        known.clear();
        forget();
        dirty = true;
    }

    /** The feed is at this component now; another one's operators are dropped. */
    public void setComponent(final String jid) {
        final String lower = jid.toLowerCase(Locale.ROOT);
        rediscover = false;
        if (!lower.equals(component)) {
            component = lower;
            forget();
        }
        dirty = true;
    }

    /** Look for the feed on the next connection. */
    public void setRediscover() {
        rediscover = true;
        dirty = true;
    }

    /** No feed for this account: its operators lose their addresses. Returns whether any did. */
    public boolean feedGone() {
        rediscover = true;
        dirty = true;
        final boolean had = !byUid.isEmpty();
        forget();
        return had;
    }

    private void forget() {
        ver = null;
        bridgeUidPrefix = DEFAULT_BRIDGE_UID_PREFIX;
        byUid.clear();
        pending = 0;
        buffer.clear();
    }

    /** Returns and clears whether there's something to store. */
    public boolean takeDirty() {
        final boolean was = dirty;
        dirty = false;
        return was;
    }

    public void requestSent() {
        pending++;
    }

    /** A request got no answer; the pushes it held back are applied if they can be. */
    public Outcome requestFailed() {
        pending = Math.max(0, pending - 1);
        return pending == 0 && ver != null ? replay() : Outcome.UNCHANGED;
    }

    /** The answer to a subscribe or a get. */
    public Outcome answer(final Batch answer) {
        pending = Math.max(0, pending - 1);
        Outcome outcome = Outcome.UNCHANGED;
        if (answer.since == null) {
            outcome = replace(answer.contacts);
            setVer(answer.ver);
        } else if (ver == null || compare(answer.ver, ver) > 0) {
            outcome = apply(answer.contacts);
            setVer(answer.ver);
        }
        // else: pushes have already brought us past it
        if (answer.ver.equals(ver)) {
            // also when no operator changed: the admin can change the prefix alone
            outcome = merge(outcome, setBridgeUidPrefix(answer.bridgeUidPrefix));
        }
        if (pending == 0) {
            outcome = merge(outcome, replay());
        }
        return outcome;
    }

    /** A push; held back while an answer is awaited, as it may have overtaken it. */
    public Outcome push(final Batch push) {
        if (pending > 0 || ver == null) {
            if (buffer.size() >= MAX_BUFFERED) {
                buffer.remove(0);
            }
            buffer.add(push);
            return Outcome.UNCHANGED;
        }
        if (compare(push.ver, ver) <= 0) {
            return Outcome.UNCHANGED;
        }
        Outcome outcome;
        if (push.since == null) {
            outcome = replace(push.contacts);
        } else if (compare(push.since, ver) <= 0) {
            outcome = apply(push.contacts);
        } else {
            return Outcome.GAP;
        }
        outcome = merge(outcome, setBridgeUidPrefix(push.bridgeUidPrefix));
        setVer(push.ver);
        return outcome;
    }

    private Outcome replay() {
        final List<Batch> held = new ArrayList<>(buffer);
        buffer.clear();
        Outcome outcome = Outcome.UNCHANGED;
        for (final Batch push : held) {
            outcome = merge(outcome, push(push));
        }
        return outcome;
    }

    private static Outcome merge(final Outcome a, final Outcome b) {
        if (a == Outcome.GAP || b == Outcome.GAP) {
            return Outcome.GAP;
        }
        return a == Outcome.CHANGED || b == Outcome.CHANGED ? Outcome.CHANGED
                : Outcome.UNCHANGED;
    }

    private void setVer(final String newVer) {
        if (!newVer.equals(ver)) {
            ver = newVer;
            dirty = true;
        }
    }

    private Outcome setBridgeUidPrefix(final String prefix) {
        if (prefix.equals(bridgeUidPrefix)) {
            return Outcome.UNCHANGED;
        }
        bridgeUidPrefix = prefix;
        dirty = true;
        return Outcome.CHANGED;
    }

    /** The complete list: who isn't in it was removed. */
    private Outcome replace(final List<Operator> contacts) {
        final Map<String, Operator> fresh = new LinkedHashMap<>();
        for (final Operator c : contacts) {
            if (!c.isRemoved()) {
                fresh.put(c.uid, c);
                remember(c);
            }
        }
        if (fresh.equals(byUid)) {
            return Outcome.UNCHANGED;
        }
        byUid.clear();
        byUid.putAll(fresh);
        dirty = true;
        return Outcome.CHANGED;
    }

    private Outcome apply(final List<Operator> contacts) {
        boolean changed = false;
        for (final Operator c : contacts) {
            if (c.isRemoved()) {
                changed |= byUid.remove(c.uid) != null;
            } else {
                changed |= !c.equals(byUid.put(c.uid, c));
                remember(c);
            }
        }
        dirty |= changed;
        return changed ? Outcome.CHANGED : Outcome.UNCHANGED;
    }

    private void remember(final Operator c) {
        if (!c.equals(known.remove(c.resource))) {
            dirty = true;
        }
        known.put(c.resource, c);
        final Iterator<String> oldest = known.keySet().iterator();
        while (known.size() > MAX_KNOWN && oldest.hasNext()) {
            oldest.next();
            oldest.remove();
        }
    }

    public Snapshot snapshot() {
        return new Snapshot(account, component, bridgeUidPrefix, byUid.values(),
                known.values());
    }

    public String toJson() throws JSONException {
        final JSONArray contacts = new JSONArray();
        for (final Operator c : byUid.values()) {
            contacts.put(c.toJson());
        }
        final JSONArray remembered = new JSONArray();
        for (final Operator c : known.values()) {
            remembered.put(c.toJson());
        }
        return new JSONObject().putOpt("account", account).putOpt("component", component)
                .put("rediscover", rediscover).putOpt("ver", ver)
                .put("bridgeUidPrefix", bridgeUidPrefix).put("contacts", contacts)
                .put("known", remembered).toString();
    }

    /** The stored state; an empty one if there's none or it can't be read. */
    public static MeshMapping fromJson(@Nullable final String text) throws JSONException {
        final MeshMapping m = new MeshMapping();
        if (text == null) {
            return m;
        }
        final JSONObject o = new JSONObject(text);
        m.account = Strings.emptyToNull(o.optString("account"));
        m.component = Strings.emptyToNull(o.optString("component"));
        m.rediscover = o.optBoolean("rediscover");
        final String ver = Strings.emptyToNull(o.optString("ver"));
        m.ver = isVersion(ver) ? ver : null;
        m.bridgeUidPrefix = prefixOrDefault(o.optString("bridgeUidPrefix"));
        final JSONArray known = o.optJSONArray("known");
        for (int i = 0; known != null && i < known.length(); i++) {
            final Operator c = Operator.fromJson(known.getJSONObject(i));
            if (c != null) {
                m.known.put(c.resource, c);
            }
        }
        final JSONArray contacts = o.optJSONArray("contacts");
        for (int i = 0; contacts != null && i < contacts.length(); i++) {
            final Operator c = Operator.fromJson(contacts.getJSONObject(i));
            if (c != null && !c.isRemoved()) {
                m.byUid.put(c.uid, c);
            }
        }
        return m;
    }

    /** What the other threads read: immutable. */
    public static final class Snapshot {

        public static final Snapshot EMPTY = new Snapshot(null, null,
                DEFAULT_BRIDGE_UID_PREFIX, Collections.emptyList(), Collections.emptyList());

        @Nullable
        private final String account;
        /** Lower case. */
        @Nullable
        private final String component;
        private final String bridgeUidPrefix;
        private final Map<String, Operator> byUid = new HashMap<>();
        /** Known and current operators; current ones win. */
        private final Map<String, Operator> byResource = new HashMap<>();
        private final ListMultimap<String, Operator> byJid = ArrayListMultimap.create();
        private final ListMultimap<String, Operator> byCallsign = ArrayListMultimap.create();

        private Snapshot(@Nullable final String account, @Nullable final String component,
                final String bridgeUidPrefix, final Collection<Operator> current,
                final Collection<Operator> known) {
            this.account = account;
            this.component = component;
            this.bridgeUidPrefix = bridgeUidPrefix;
            for (final Operator c : known) {
                byResource.put(c.resource, c);
            }
            for (final Operator c : current) {
                byUid.put(c.uid, c);
                byResource.put(c.resource, c);
                byJid.put(c.jid, c);
                if (c.callsign != null) {
                    byCallsign.put(c.callsign.toLowerCase(Locale.ROOT), c);
                }
            }
        }

        /** Whether it's the feed of this account (a lower-case bare address). */
        public boolean isFor(@Nullable final String bareAccount) {
            return account != null && account.equals(bareAccount);
        }

        @Nullable
        public String component() {
            return component;
        }

        /** The operators on the feed now, removed ones excluded. */
        public Collection<Operator> current() {
            return Collections.unmodifiableCollection(byUid.values());
        }

        /**
         * The operator an ATAK contact is: by CoT UID, else by a callsign only one operator has,
         * ignoring case. Null for XMPP users the bridge announces.
         */
        @Nullable
        public Operator match(@Nullable final String uid, @Nullable final String callsign) {
            if (uid == null || uid.startsWith(bridgeUidPrefix)) {
                return null;
            }
            final Operator byId = byUid.get(uid);
            if (byId != null || callsign == null) {
                return byId;
            }
            final List<Operator> named = byCallsign.get(callsign.toLowerCase(Locale.ROOT));
            return named.size() == 1 ? named.get(0) : null;
        }

        /**
         * The address a chat with the operator is kept under: their resource at the component,
         * stable through callsign changes and apart from operators sharing a callsign.
         */
        public String chatAddress(final Operator c) {
            return c.resource + "@" + component;
        }

        /**
         * The chat address for one of an operator's addresses, or null if it isn't one, or is
         * already. A bare address counts only if one operator has it.
         */
        @Nullable
        public String chatAddressOf(@Nullable final String local, final String domain,
                @Nullable final String resource) {
            if (!atComponent(local, domain)) {
                return null;
            }
            if (!Strings.isNullOrEmpty(resource)) {
                return resource.toLowerCase(Locale.ROOT) + "@" + component;
            }
            final String lower = local.toLowerCase(Locale.ROOT);
            if (byResource.containsKey(lower)) {
                return null;
            }
            final List<Operator> owners = byJid.get(lower + "@" + component);
            return owners.size() == 1 ? chatAddress(owners.get(0)) : null;
        }

        /** The operator's current full address for a chat address, or null. */
        @Nullable
        public String destination(@Nullable final String local, final String domain) {
            final Operator c = atComponent(local, domain)
                    ? byResource.get(local.toLowerCase(Locale.ROOT)) : null;
            return c == null ? null : c.jid + "/" + c.resource;
        }

        /** The operator's callsign for a chat address, or null. */
        @Nullable
        public String name(@Nullable final String local, final String domain) {
            final Operator c = atComponent(local, domain)
                    ? byResource.get(local.toLowerCase(Locale.ROOT)) : null;
            return c == null ? null : c.callsign;
        }

        private boolean atComponent(@Nullable final String local, final String domain) {
            return component != null && !Strings.isNullOrEmpty(local)
                    && component.equalsIgnoreCase(domain);
        }
    }

    /** A blank prefix would make every contact a bridged user. */
    private static String prefixOrDefault(@Nullable final String prefix) {
        return prefix == null || prefix.trim().isEmpty() ? DEFAULT_BRIDGE_UID_PREFIX : prefix;
    }

    static boolean isVersion(@Nullable final String text) {
        if (Strings.isNullOrEmpty(text)) {
            return false;
        }
        try {
            Long.parseUnsignedLong(text);
            return true;
        } catch (final NumberFormatException e) {
            return false;
        }
    }

    static int compare(final String a, final String b) {
        return Long.compareUnsigned(Long.parseUnsignedLong(a), Long.parseUnsignedLong(b));
    }

    private static boolean isStatus(@Nullable final String status) {
        return STATUS_ON_AIR.equals(status) || STATUS_OFF_AIR.equals(status)
                || STATUS_REMOVED.equals(status);
    }
}
