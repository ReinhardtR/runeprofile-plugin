package com.runeprofile.panels;

import com.runeprofile.RuneProfileApiClient;
import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.autosync.PlayerDataService;
import com.runeprofile.data.AccountInfo;
import net.runelite.api.Client;
import org.junit.Test;

import javax.swing.*;
import java.awt.*;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.*;

public class ProfileTabPanelTest {
    private final List<CompletableFuture<AccountInfo>> requests = new ArrayList<>();
    private final ProfileTabPanel panel = createPanel();

    private ProfileTabPanel createPanel() {
        // Every call answers null, like a client that is hopping worlds
        Client client = (Client) Proxy.newProxyInstance(
                Client.class.getClassLoader(), new Class[]{Client.class}, (proxy, method, args) -> null);
        RuneProfilePlugin plugin = new RuneProfilePlugin();
        RuneProfileApiClient api = new RuneProfileApiClient() {
            @Override
            public CompletableFuture<AccountInfo> getAccountAsync(String accountHash) {
                requests.add(new CompletableFuture<>());
                return requests.get(requests.size() - 1);
            }
        };
        PlayerDataService playerData = new PlayerDataService() {
            @Override
            public CompletableFuture<String> getAccountIdAsync() {
                return CompletableFuture.completedFuture("id");
            }
        };
        return new ProfileTabPanel(plugin, api, playerData, null, new MainButtonsPanel(plugin, client));
    }

    private void answer(int request, String username, String clanName, boolean canCustomizeClan) throws Exception {
        requests.get(request).complete(
                new AccountInfo(username, "Normal", clanName, canCustomizeClan, "2026-01-01T00:00:00Z", "2026-01-01T00:00:00Z"));
        SwingUtilities.invokeAndWait(() -> { });
    }

    /** Of the card that shows, all labels and buttons. */
    private static List<String> getTexts(Container container) {
        List<String> texts = new ArrayList<>();
        for (Component child : container.getComponents()) {
            if (!child.isVisible()) continue;
            if (child instanceof JLabel) texts.add(((JLabel) child).getText());
            else if (child instanceof AbstractButton) texts.add(((AbstractButton) child).getText());
            else if (child instanceof Container) texts.addAll(getTexts((Container) child));
        }
        return texts;
    }

    @Test
    public void onlyShowsTheAccountThatIsPlayed() throws Exception {
        panel.refresh(false);
        panel.reset();
        panel.refresh(false);
        panel.refresh(false);
        assertEquals(2, requests.size());

        answer(0, "First", "Clan", true);
        assertEquals(List.of("Loading..."), getTexts(panel));

        answer(1, "Second", null, false);
        assertTrue(getTexts(panel).contains("Second"));
        assertFalse(getTexts(panel).contains("Customize Clan"));

        // Loaded, so opening the panel again asks nothing
        panel.refresh(false);
        assertEquals(2, requests.size());
    }

    @Test
    public void ignoresALateAnswerAfterTheNewOne() throws Exception {
        panel.refresh(false);
        panel.refresh(true);
        answer(1, "Second", null, false);
        answer(0, "First", "Clan", true);
        assertTrue(getTexts(panel).contains("Second"));
    }

    /** Hidden rows count too, as the grid keeps a gap for those. */
    private int countInfoRows() {
        return ((Container) ((Container) panel.getComponent(1)).getComponent(0)).getComponentCount();
    }

    @Test
    public void leavesNoGapWithoutAClan() throws Exception {
        panel.refresh(true);
        answer(0, "Player", "Clan", true);
        List<String> texts = getTexts(panel);
        assertEquals(texts.indexOf("Account Type") + 2, texts.indexOf("Clan"));
        assertTrue(texts.contains("Customize Clan"));
        assertEquals(5, countInfoRows());

        panel.refresh(true);
        answer(1, "Player", null, true);
        assertFalse(getTexts(panel).contains("Clan"));
        assertEquals(4, countInfoRows());
    }

    @Test
    public void openProfileDoesNothingWhileHopping() {
        MainButtonsPanel buttons = (MainButtonsPanel) ((Container) panel.getComponent(1)).getComponent(2);
        for (Component button : ((Container) buttons.getComponent(0)).getComponents()) {
            if (((JButton) button).getText().equals("Open Profile")) ((JButton) button).doClick();
        }
    }

    private static void layOut(Container container) {
        container.doLayout();
        for (Component child : container.getComponents()) {
            if (child instanceof Container) layOut((Container) child);
        }
    }

    @Test
    public void keepsDeleteAtTheBottom() throws Exception {
        panel.refresh(true);
        answer(0, "Player", "Clan", true);
        MainButtonsPanel buttons = (MainButtonsPanel) ((Container) panel.getComponent(1)).getComponent(2);
        Component others = buttons.getComponent(0);
        Component delete = buttons.getComponent(1);
        assertEquals("Delete Profile", ((JButton) delete).getText());

        // Taller than the content: at the bottom, inside the border
        panel.setSize(225, 700);
        layOut(panel);
        assertEquals(690, SwingUtilities.convertPoint(delete, 0, delete.getHeight(), panel).y);
        assertEquals(30, delete.getHeight());

        // No room to spare: right under the other buttons
        panel.setSize(225, panel.getComponent(1).getPreferredSize().height);
        layOut(panel);
        assertEquals(others.getY() + others.getHeight(), delete.getY());
    }
}
