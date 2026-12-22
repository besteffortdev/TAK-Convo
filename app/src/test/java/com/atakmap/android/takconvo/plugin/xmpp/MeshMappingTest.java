package com.atakmap.android.takconvo.plugin.xmpp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class MeshMappingTest {

    private static final String MESH = "mesh.example.org";
    private static final MeshMapping.Operator BLAZER = op("S-1-5-21-500", "blazer", "3f2a9c1d",
            MeshMapping.STATUS_ON_AIR, "BLAZER");
    private static final MeshMapping.Operator ANVIL = op("ANDROID-0123", "anvil", "77b0e412",
            MeshMapping.STATUS_OFF_AIR, "ANVIL");
    private static final MeshMapping.Operator COBRA = op("S-1-5-21-500", "cobra", "3f2a9c1d",
            MeshMapping.STATUS_ON_AIR, "COBRA");
    private static final MeshMapping.Operator VIPER = op("ANDROID-fedc", "viper", "0c9d11aa",
            MeshMapping.STATUS_ON_AIR, "VIPER");

    private MeshMapping m;

    private static MeshMapping.Operator op(final String uid, final String local,
            final String resource, final String status, final String callsign) {
        return MeshMapping.Operator.of(uid, local + "@" + MESH, resource, status, callsign,
                "Cyan", "Team Member", "2026-12-13T19:48:25Z");
    }

    private static MeshMapping.Operator removed(final MeshMapping.Operator c) {
        return MeshMapping.Operator.of(c.uid, c.jid, c.resource, MeshMapping.STATUS_REMOVED,
                null, null, null, null);
    }

    private static MeshMapping.Batch batch(final String ver, final String since,
            final MeshMapping.Operator... contacts) {
        return bridged(null, ver, since, contacts);
    }

    private static MeshMapping.Batch bridged(final String prefix, final String ver,
            final String since, final MeshMapping.Operator... contacts) {
        return MeshMapping.Batch.of(ver, since, prefix, Arrays.asList(contacts));
    }

    @Before
    public void setUp() {
        m = new MeshMapping();
        m.reset("alice@example.org");
        m.setComponent(MESH);
    }

    private void subscribed(final MeshMapping.Batch answer) {
        m.requestSent();
        m.answer(answer);
    }

    @Test
    public void completeListReplaces() {
        subscribed(batch("10", null, BLAZER, ANVIL));
        assertEquals(2, m.snapshot().current().size());
        m.requestSent();
        assertEquals(MeshMapping.Outcome.CHANGED, m.answer(batch("20", null, ANVIL)));
        assertNull(m.snapshot().match(BLAZER.uid, null));
        assertEquals("20", m.ver());
    }

    @Test
    public void changesApplyAndRemove() {
        subscribed(batch("10", null, BLAZER, ANVIL));
        m.requestSent();
        assertEquals(MeshMapping.Outcome.CHANGED,
                m.answer(batch("12", "10", removed(ANVIL))));
        assertNull(m.snapshot().match(ANVIL.uid, null));
        assertNotNull(m.snapshot().match(BLAZER.uid, null));
    }

    @Test
    public void nothingChanged() {
        subscribed(batch("10", null, BLAZER));
        m.requestSent();
        assertEquals(MeshMapping.Outcome.UNCHANGED, m.answer(batch("10", "10")));
    }

    @Test
    public void pushAppliesInOrder() {
        subscribed(batch("10", null, BLAZER));
        assertEquals(MeshMapping.Outcome.CHANGED, m.push(batch("11", "10", COBRA, VIPER)));
        assertEquals("cobra@" + MESH, m.snapshot().match(BLAZER.uid, null).jid);
        assertEquals("11", m.ver());
        // already have it
        assertEquals(MeshMapping.Outcome.UNCHANGED, m.push(batch("11", "10", BLAZER)));
        assertEquals("COBRA", m.snapshot().match(BLAZER.uid, null).callsign);
    }

    @Test
    public void pushPastOurVersionIsAGap() {
        subscribed(batch("10", null, BLAZER));
        assertEquals(MeshMapping.Outcome.GAP, m.push(batch("13", "12", VIPER)));
        assertEquals("10", m.ver());
    }

    @Test
    public void pushWithoutSinceReplaces() {
        subscribed(batch("10", null, BLAZER, ANVIL));
        m.push(batch("11", null, VIPER));
        assertEquals(1, m.snapshot().current().size());
        assertNotNull(m.snapshot().match(VIPER.uid, null));
    }

    @Test
    public void pushOvertakingTheAnswerWaitsForIt() {
        m.requestSent();
        assertEquals(MeshMapping.Outcome.UNCHANGED, m.push(batch("11", "10", VIPER)));
        assertNull(m.snapshot().match(VIPER.uid, null));
        assertEquals(MeshMapping.Outcome.CHANGED, m.answer(batch("10", null, BLAZER)));
        assertNotNull(m.snapshot().match(VIPER.uid, null));
        assertNotNull(m.snapshot().match(BLAZER.uid, null));
        assertEquals("11", m.ver());
    }

    @Test
    public void heldPushAlreadyInTheAnswerIsIgnored() {
        subscribed(batch("10", null, BLAZER));
        m.requestSent();
        m.push(batch("11", "10", COBRA));
        m.answer(batch("11", "10", COBRA));
        assertEquals("COBRA", m.snapshot().match(BLAZER.uid, null).callsign);
        assertEquals("11", m.ver());
    }

    @Test
    public void olderChangesAnswerDoesNotUndoPushes() {
        subscribed(batch("10", null, BLAZER));
        m.push(batch("12", "10", COBRA));
        m.requestSent();
        m.answer(batch("11", "10", BLAZER));
        assertEquals("COBRA", m.snapshot().match(BLAZER.uid, null).callsign);
        assertEquals("12", m.ver());
    }

    @Test
    public void versionsCompareAsUnsigned64Bit() {
        subscribed(batch("9223372036854775807", null, BLAZER));
        assertEquals(MeshMapping.Outcome.CHANGED,
                m.push(batch("9223372036854775808", "9223372036854775807", VIPER)));
        assertNull(MeshMapping.Batch.of("x", null, null, Collections.emptyList()));
        assertNull(MeshMapping.Batch.of("1", "-", null, Collections.emptyList()));
    }

    @Test
    public void unusableContactsAreRefused() {
        assertNull(MeshMapping.Operator.of("u", "blazer@" + MESH, "r", "flying", null, null,
                null, null));
        assertNull(MeshMapping.Operator.of("u", "blazer@" + MESH + "/r", "r",
                MeshMapping.STATUS_ON_AIR, null, null, null, null));
        assertNull(MeshMapping.Operator.of("", "blazer@" + MESH, "r",
                MeshMapping.STATUS_ON_AIR, null, null, null, null));
    }

    @Test
    public void matchesByUidThenUniqueCallsign() {
        subscribed(batch("10", null, BLAZER, ANVIL));
        final MeshMapping.Snapshot s = m.snapshot();
        assertEquals(BLAZER, s.match(BLAZER.uid, "something else"));
        assertEquals(ANVIL, s.match("other-uid", "anvil"));
        assertNull(s.match("other-uid", "nobody"));
    }

    @Test
    public void bridgedUserNamedLikeAnOperatorIsNotTheOperator() {
        // a server that gives no prefix, or a blank one: the default
        for (final String prefix : new String[] {null, "", " "}) {
            m.reset("alice@example.org");
            m.setComponent(MESH);
            subscribed(bridged(prefix, "10", null, BLAZER));
            final MeshMapping.Snapshot s = m.snapshot();
            assertNull(s.match("OPENFIRE.alice", "BLAZER"));
            assertEquals(BLAZER, s.match(BLAZER.uid, "BLAZER"));
            assertEquals(BLAZER, s.match("other-uid", "BLAZER"));
        }
    }

    @Test
    public void bridgePrefixFollowsTheFeed() {
        subscribed(bridged("XMPP.", "10", null, BLAZER));
        assertNull(m.snapshot().match("XMPP.alice", "BLAZER"));
        assertEquals(BLAZER, m.snapshot().match("OPENFIRE.alice", "BLAZER"));
        // changed alone, in an answer without changes
        m.requestSent();
        assertEquals(MeshMapping.Outcome.CHANGED, m.answer(bridged("CHAT.", "10", "10")));
        assertNull(m.snapshot().match("CHAT.alice", "BLAZER"));
        // and in a push
        assertEquals(MeshMapping.Outcome.CHANGED, m.push(bridged("NET.", "11", "10")));
        assertNull(m.snapshot().match("NET.alice", "BLAZER"));
        // an answer older than the push doesn't bring the old one back
        m.requestSent();
        assertEquals(MeshMapping.Outcome.UNCHANGED, m.answer(bridged("CHAT.", "10", "10")));
        assertNull(m.snapshot().match("NET.alice", "BLAZER"));
    }

    @Test
    public void bridgePrefixIsStored() throws JSONException {
        subscribed(bridged("XMPP.", "10", null, BLAZER));
        assertNull(MeshMapping.fromJson(m.toJson()).snapshot().match("XMPP.alice", "BLAZER"));
        // stored before the prefix was
        final JSONObject older = new JSONObject(m.toJson());
        older.remove("bridgeUidPrefix");
        assertNull(MeshMapping.fromJson(older.toString()).snapshot()
                .match("OPENFIRE.alice", "BLAZER"));
    }

    @Test
    public void sharedCallsignIsNotGuessed() {
        final MeshMapping.Operator twin = op("ANDROID-twin", "blazer", "aaaa0001",
                MeshMapping.STATUS_ON_AIR, "BLAZER");
        subscribed(batch("10", null, BLAZER, twin));
        final MeshMapping.Snapshot s = m.snapshot();
        assertNull(s.match("other-uid", "BLAZER"));
        assertEquals("3f2a9c1d@" + MESH, s.chatAddress(BLAZER));
        assertEquals("aaaa0001@" + MESH, s.chatAddress(twin));
        // a bare address two operators share stays as it is
        assertNull(s.chatAddressOf("blazer", MESH, null));
        assertEquals("aaaa0001@" + MESH, s.chatAddressOf("blazer", MESH, "AAAA0001"));
    }

    @Test
    public void chatAddressesSurviveACallsignChange() {
        subscribed(batch("10", null, BLAZER));
        assertEquals("3f2a9c1d@" + MESH, m.snapshot().chatAddressOf("blazer", MESH, null));
        m.push(batch("11", "10", COBRA));
        final MeshMapping.Snapshot s = m.snapshot();
        assertEquals("3f2a9c1d@" + MESH, s.chatAddressOf("cobra", "MESH.example.org",
                "3f2a9c1d"));
        assertEquals("cobra@" + MESH + "/3f2a9c1d", s.destination("3f2a9c1d", MESH));
        assertEquals("COBRA", s.name("3F2A9C1D", MESH));
        // already a chat address; not the component's; not an operator
        assertNull(s.chatAddressOf("3f2a9c1d", MESH, null));
        assertNull(s.chatAddressOf("cobra", "example.org", "3f2a9c1d"));
        assertNull(s.destination("alice", MESH));
        assertNull(s.name(null, MESH));
    }

    @Test
    public void removedOperatorsKeepTheirName() {
        subscribed(batch("10", null, BLAZER));
        m.push(batch("11", "10", removed(BLAZER)));
        final MeshMapping.Snapshot s = m.snapshot();
        assertTrue(s.current().isEmpty());
        assertEquals("BLAZER", s.name("3f2a9c1d", MESH));
        assertEquals("blazer@" + MESH + "/3f2a9c1d", s.destination("3f2a9c1d", MESH));
    }

    @Test
    public void feedGoneDropsTheOperators() {
        subscribed(batch("10", null, BLAZER));
        assertTrue(m.feedGone());
        assertTrue(m.rediscover());
        assertNull(m.ver());
        assertTrue(m.snapshot().current().isEmpty());
        m.setComponent(MESH);
        assertFalse(m.rediscover());
    }

    @Test
    public void anotherComponentStartsOver() {
        subscribed(batch("10", null, BLAZER));
        m.setComponent("contacts.example.org");
        assertNull(m.ver());
        assertTrue(m.snapshot().current().isEmpty());
    }

    @Test
    public void storedAndReadBack() throws JSONException {
        subscribed(batch("10", null, BLAZER, ANVIL));
        m.push(batch("11", "10", removed(ANVIL)));
        final MeshMapping read = MeshMapping.fromJson(m.toJson());
        assertEquals("alice@example.org", read.account());
        assertEquals(MESH, read.component());
        assertEquals("11", read.ver());
        assertEquals(BLAZER, read.snapshot().match(BLAZER.uid, null));
        assertNull(read.snapshot().match(ANVIL.uid, null));
        assertEquals("ANVIL", read.snapshot().name("77b0e412", MESH));
        assertTrue(read.snapshot().isFor("alice@example.org"));
        // a phone back after a restart gets the changes since it left
        read.requestSent();
        assertEquals(MeshMapping.Outcome.CHANGED, read.answer(batch("12", "11", VIPER)));
    }

    @Test
    public void nothingStoredIsEmpty() throws JSONException {
        final MeshMapping empty = MeshMapping.fromJson(null);
        assertNull(empty.account());
        assertNull(empty.ver());
        assertFalse(empty.snapshot().isFor("alice@example.org"));
    }

    @Test
    public void storeOnlyWhenChanged() {
        subscribed(batch("10", null, BLAZER));
        assertTrue(m.takeDirty());
        m.requestSent();
        m.answer(batch("10", "10"));
        assertFalse(m.takeDirty());
    }
}
