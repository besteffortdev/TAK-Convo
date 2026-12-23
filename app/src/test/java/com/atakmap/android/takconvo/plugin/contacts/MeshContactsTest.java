package com.atakmap.android.takconvo.plugin.contacts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.atakmap.android.contact.ContactConnectorManager;
import com.atakmap.android.takconvo.plugin.FakePreferences;

import org.junit.Test;

public class MeshContactsTest {

    /** Read back with ATAK's own code, for the preference it really uses. */
    @Test
    public void meshConnectorReplacesTheOneUsedLast() {
        final FakePreferences preferences = new FakePreferences();
        preferences.edit().putString("contact.connector.default.S-1-5-21-500",
                "connector.geochat").apply();
        assertEquals("connector.geochat",
                ContactConnectorManager.getDefaultConnectorType(preferences, "S-1-5-21-500"));

        MeshContacts.makeDefault(preferences, "S-1-5-21-500");

        assertEquals(MeshConnector.CONNECTOR_TYPE,
                ContactConnectorManager.getDefaultConnectorType(preferences, "S-1-5-21-500"));
        assertNull(ContactConnectorManager.getDefaultConnectorType(preferences, "ANDROID-0123"));
    }
}
