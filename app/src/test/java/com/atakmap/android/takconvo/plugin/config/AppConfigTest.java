package com.atakmap.android.takconvo.plugin.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.atakmap.android.takconvo.plugin.FakePreferences;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class AppConfigTest {

    private static AppConfig config(final Object... keysAndValues) {
        final Map<String, Object> values = new HashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            values.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return new AppConfig(values, false, null, false);
    }

    /** What managing the domain gives: the server, approved without asking. */
    private static AppConfig managing(final ServerIdentity server) {
        return new AppConfig(new HashMap<>(), false, server, false);
    }

    private static ServerIdentity server(final String takServer) {
        return ServerIdentity.of(true, takServer, "xmpp.example.org", null, 5222, true, false,
                null, null);
    }

    @Test
    public void managedValuesBecomePreferences() {
        final FakePreferences prefs = new FakePreferences();
        config(XmppSettings.KEY_DOMAIN, "xmpp.example.org",
                XmppSettings.KEY_USE_CALLSIGN, Boolean.FALSE).applyTo(prefs, AppConfig.NONE);
        assertEquals("xmpp.example.org", prefs.getString(XmppSettings.KEY_DOMAIN, null));
        assertFalse(prefs.getBoolean(XmppSettings.KEY_USE_CALLSIGN, true));
    }

    @Test
    public void aNewDomainResetsTheServerSettingsItDoesNotManage() {
        final FakePreferences prefs = new FakePreferences();
        prefs.edit().putString(XmppSettings.KEY_DOMAIN, "old.example")
                .putString(XmppSettings.KEY_HOST, "host.old.example")
                .putString(XmppSettings.KEY_PORT, "5333")
                .putString(XmppSettings.KEY_TAK_SERVER, "tak.old.example")
                .putString(XmppSettings.KEY_TRUSTED_CA, "/sdcard/old.pem")
                .putBoolean(XmppSettings.KEY_USE_TAK_CREDENTIALS, false)
                .putBoolean(XmppSettings.KEY_USE_TAK_TRUSTSTORE, false)
                .putBoolean(XmppSettings.KEY_USE_ANDROID_CA_STORE, true)
                .putString(XmppSettings.KEY_CHANNEL_SERVER, "user.example.org").apply();
        config(XmppSettings.KEY_DOMAIN, "xmpp.example.org", XmppSettings.KEY_PORT, "5223")
                .applyTo(prefs, AppConfig.NONE);

        assertEquals("5223", prefs.getString(XmppSettings.KEY_PORT, null));
        for (final String key : new String[] {XmppSettings.KEY_HOST,
                XmppSettings.KEY_TAK_SERVER, XmppSettings.KEY_TRUSTED_CA,
                XmppSettings.KEY_USE_TAK_CREDENTIALS, XmppSettings.KEY_USE_TAK_TRUSTSTORE,
                XmppSettings.KEY_USE_ANDROID_CA_STORE}) {
            assertFalse(key, prefs.contains(key));
        }
        // not about the server
        assertEquals("user.example.org", prefs.getString(XmppSettings.KEY_CHANNEL_SERVER, null));
    }

    @Test
    public void theUserChangesTheServerSettingsTheDomainDoesNotManage() {
        final FakePreferences prefs = new FakePreferences();
        final AppConfig config = config(XmppSettings.KEY_DOMAIN, "xmpp.example.org");
        config.applyTo(prefs, AppConfig.NONE);
        prefs.edit().putBoolean(XmppSettings.KEY_USE_TAK_CREDENTIALS, false)
                .putString(XmppSettings.KEY_HOST, "host.example.org").apply();
        assertFalse(config.isManaged(XmppSettings.KEY_USE_TAK_CREDENTIALS));
        assertFalse(config.enforce(prefs, XmppSettings.KEY_USE_TAK_CREDENTIALS));
        assertFalse(config.enforce(prefs, XmppSettings.KEY_HOST));

        // the next start, and each time ATAK shows
        config.applyTo(prefs, AppConfig.NONE);
        config.applyTo(prefs, config);
        assertFalse(prefs.getBoolean(XmppSettings.KEY_USE_TAK_CREDENTIALS, true));
        assertEquals("host.example.org", prefs.getString(XmppSettings.KEY_HOST, null));
    }

    @Test
    public void keysNoLongerManagedGoBackToTheirDefault() {
        final FakePreferences prefs = new FakePreferences();
        final AppConfig before = config(XmppSettings.KEY_DOMAIN, "xmpp.example.org",
                XmppSettings.KEY_USE_CALLSIGN, Boolean.FALSE);
        before.applyTo(prefs, AppConfig.NONE);
        prefs.edit().putString(XmppSettings.KEY_CHANNEL_SERVER, "user.example.org").apply();

        config(XmppSettings.KEY_USE_CALLSIGN, Boolean.FALSE).applyTo(prefs, before);
        assertFalse(prefs.contains(XmppSettings.KEY_DOMAIN));
        assertFalse(prefs.getBoolean(XmppSettings.KEY_USE_CALLSIGN, true));
        // never managed: the user's
        assertEquals("user.example.org", prefs.getString(XmppSettings.KEY_CHANNEL_SERVER, null));
    }

    @Test
    public void aChangeToAManagedKeyIsUndone() {
        final FakePreferences prefs = new FakePreferences();
        final AppConfig config = config(XmppSettings.KEY_DOMAIN, "xmpp.example.org");
        config.applyTo(prefs, AppConfig.NONE);
        assertFalse(config.enforce(prefs, XmppSettings.KEY_DOMAIN));

        // e.g. a .pref import
        prefs.edit().putString(XmppSettings.KEY_DOMAIN, "evil.example").apply();
        assertTrue(config.enforce(prefs, XmppSettings.KEY_DOMAIN));
        assertEquals("xmpp.example.org", prefs.getString(XmppSettings.KEY_DOMAIN, null));
        assertFalse(config.enforce(prefs, XmppSettings.KEY_DOMAIN));
        // not managed: left alone
        prefs.edit().putString(XmppSettings.KEY_CHANNEL_SERVER, "x.example").apply();
        assertFalse(config.enforce(prefs, XmppSettings.KEY_CHANNEL_SERVER));
    }

    @Test
    public void aManagedBooleanStoredAsStringIsRewritten() {
        final FakePreferences prefs = new FakePreferences();
        prefs.edit().putString(XmppSettings.KEY_ENABLED, "true").apply();
        final AppConfig config = config(XmppSettings.KEY_ENABLED, Boolean.TRUE);
        assertTrue(config.enforce(prefs, XmppSettings.KEY_ENABLED));
        assertTrue(prefs.getBoolean(XmppSettings.KEY_ENABLED, false));
    }

    @Test
    public void approvesTheServerItSets() {
        final AppConfig anyTakServer = managing(server(null));
        assertTrue(anyTakServer.approves(server("tak.example.org"), null));
        assertTrue(anyTakServer.approves(server("tak.partner.net"), null));
        assertFalse(anyTakServer.approves(ServerIdentity.of(true, null, "evil.example", null,
                5222, true, false, null, null), null));

        final AppConfig named = managing(server("tak.example.org"));
        assertTrue(named.approves(server("tak.example.org"), "tak.example.org"));
        assertFalse(named.approves(server("tak.partner.net"), null));

        assertFalse(AppConfig.NONE.approves(server("tak.example.org"), null));
    }

    @Test
    public void aServerSettingTheUserChangedNeedsApproval() {
        final AppConfig config = managing(server(null));
        final String domain = "xmpp.example.org";
        final String tak = "tak.example.org";
        for (final ServerIdentity changed : new ServerIdentity[] {
                ServerIdentity.of(false, null, domain, null, 5222, true, false, null, null),
                ServerIdentity.of(true, tak, domain, "evil.example", 5222, true, false, null,
                        null),
                ServerIdentity.of(true, tak, domain, null, 5223, true, false, null, null),
                ServerIdentity.of(true, tak, domain, null, 5222, false, false, null, null),
                ServerIdentity.of(true, tak, domain, null, 5222, true, true, null, null),
                ServerIdentity.of(true, tak, domain, null, 5222, true, false, "/sdcard/ca.pem",
                        "00")}) {
            assertFalse(changed.serialize(), config.approves(changed, null));
        }
        // the TAK server named in the preferences, not chosen automatically
        assertFalse(config.approves(server("tak.partner.net"), "tak.partner.net"));

        // an XMPP login the MDM chose: a TAK server left in the preferences doesn't count
        final ServerIdentity login =
                ServerIdentity.of(false, null, domain, null, 5222, true, false, null, null);
        assertTrue(managing(login).approves(login, "tak.partner.net"));
    }

    @Test
    public void state() {
        assertTrue(AppConfig.NONE.isEmpty());
        final AppConfig config = config(XmppSettings.KEY_DOMAIN, "xmpp.example.org");
        assertFalse(config.isEmpty());
        assertTrue(config.isManaged(XmppSettings.KEY_DOMAIN));
        assertFalse(config.isManaged(XmppSettings.KEY_HOST));
        assertEquals(config, config(XmppSettings.KEY_DOMAIN, "xmpp.example.org"));
    }
}
