package com.runeprofile.panels;

import com.runeprofile.RuneProfileApiClient;
import com.runeprofile.autosync.PlayerDataService;
import com.runeprofile.data.AccountInfo;
import com.runeprofile.data.activities.ActivityRecord;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.ui.components.materialtabs.MaterialTab;
import net.runelite.client.ui.components.materialtabs.MaterialTabGroup;
import org.junit.Test;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.*;

public class AccountSwitchTest {
    private String account = "first";
    private final List<String> askedFor = new ArrayList<>();
    private final List<CompletableFuture<List<ActivityRecord>>> requests = new ArrayList<>();

    private final PlayerDataService playerData = new PlayerDataService() {
        @Override
        public CompletableFuture<String> getAccountIdAsync() {
            return CompletableFuture.completedFuture(account);
        }
    };
    private final RuneProfileApiClient api = new RuneProfileApiClient() {
        @Override
        public CompletableFuture<AccountInfo> getAccountAsync(String accountHash) {
            return new CompletableFuture<>();
        }

        @Override
        public CompletableFuture<List<ActivityRecord>> getValuableDropsAsync(String accountHash, int limit) {
            askedFor.add(accountHash);
            requests.add(new CompletableFuture<>());
            return requests.get(requests.size() - 1);
        }
    };
    private final ClientThread clientThread = new ClientThread() {
        @Override
        public void invokeLater(Runnable runnable) {
            runnable.run();
        }
    };
    private final DropsTabPanel drops = new DropsTabPanel(api, playerData, null, clientThread, null);
    private final LayoutPluginPanel layout = new LayoutPluginPanel(
            new ProfileTabPanel(null, api, playerData, null, new MainButtonsPanel(null, null)),
            drops,
            new SearchTabPanel(api, null, null));

    private void openDropsTab() {
        MaterialTabGroup tabs = (MaterialTabGroup) layout.getComponent(0);
        tabs.select((MaterialTab) tabs.getComponent(1));
    }

    private String getStatus() throws Exception {
        SwingUtilities.invokeAndWait(() -> { });
        Component[] texts = java.util.Arrays.stream(drops.getComponents())
                .filter((child) -> child instanceof JTextArea).toArray(Component[]::new);
        return texts[1].isVisible() ? ((JTextArea) texts[1]).getText() : null;
    }

    @Test
    public void theOpenDropsTabLoadsTheNewAccount() throws Exception {
        layout.onSessionStarted(true);
        assertTrue("Not while its tab is closed", askedFor.isEmpty());
        openDropsTab();
        requests.get(0).complete(List.of());
        assertEquals("No valuable drops tracked yet.", getStatus());

        account = "second";
        layout.onSessionStarted(true);
        assertEquals(List.of("first", "second"), askedFor);
        assertEquals("Loading...", getStatus());
    }

    @Test
    public void aLateAnswerForTheOldAccountIsIgnored() throws Exception {
        layout.onSessionStarted(true);
        openDropsTab();
        account = "second";
        layout.onSessionStarted(true);
        requests.get(0).complete(List.of());
        assertEquals("Loading...", getStatus());
        requests.get(1).complete(List.of());
        assertEquals("No valuable drops tracked yet.", getStatus());
    }

    @Test
    public void aHiddenPanelLoadsOnlyOnceItOpens() throws Exception {
        layout.onSessionStarted(true);
        openDropsTab();
        requests.get(0).complete(List.of());
        account = "second";
        layout.onSessionStarted(false);
        assertEquals(1, askedFor.size());
        assertNull(getStatus());
        layout.onPanelActivated();
        layout.onPanelActivated();
        assertEquals(List.of("first", "second"), askedFor);
    }
}
