package com.runeprofile.panels;

import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.data.CustomizePage;
import com.runeprofile.utils.Utils;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.Player;

import javax.inject.Inject;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

@Slf4j
public class MainButtonsPanel extends JPanel {
    private final JPanel wrapper = new JPanel(new GridLayout(0, 1, 0, 6));
    private final JButton customizeProfileButton;
    private final JButton customizeClanButton;
    private final JButton syncClanButton;

    @Inject
    public MainButtonsPanel(RuneProfilePlugin plugin, Client client) {
        setLayout(new BorderLayout());

        // Update Model
        JButton updateModelButton = createButton("Update Player Model");
        updateModelButton.addActionListener((e) -> plugin.updateModelAsync());
        wrapper.add(updateModelButton);

        // Open Profile
        JButton openProfileButton = createButton("Open Profile");
        openProfileButton.addActionListener(e -> {
            // Null while hopping worlds
            Player player = client.getLocalPlayer();
            if (player == null) return;
            String username = player.getName();
            if (username == null) return;
            Utils.openProfileInBrowser(username);
        });
        wrapper.add(openProfileButton);

        // Customize Profile
        customizeProfileButton = createCustomizeButton(plugin, CustomizePage.PROFILE);
        wrapper.add(customizeProfileButton);

        // Customize Clan, added once we know the player may do that
        customizeClanButton = createCustomizeButton(plugin, CustomizePage.CLAN);

        // Sync Clan, the same
        syncClanButton = createButton("Sync Clan");
        syncClanButton.addActionListener(e -> {
            syncClanButton.setEnabled(false);
            plugin.syncClanAsync().whenComplete((v, ex) -> SwingUtilities.invokeLater(() -> {
                syncClanButton.setEnabled(true);
                if (ex == null) return;
                log.warn("Could not sync the clan", ex);
                JOptionPane.showMessageDialog(
                        this,
                        Utils.getApiErrorMessage(ex, "Could not sync your clan. Please try again."),
                        "Sync Clan",
                        JOptionPane.ERROR_MESSAGE
                );
            }));
        });

        // Delete Profile, at the bottom of the side panel, away from the rest
        JButton deleteProfileButton = createButton("Delete Profile");
        deleteProfileButton.addActionListener(e -> {
            final int confirmed = JOptionPane.showConfirmDialog(
                    this,
                    "Are you sure you want to delete your profile? All activity history will be lost.\nOBS: Your profile will be re-created on next autosync or manual update.",
                    "Confirm Profile Deletion",
                    JOptionPane.YES_NO_OPTION
            );
            if (confirmed == JOptionPane.YES_OPTION) {
                plugin.deleteProfileAsync();
            }
        });
        wrapper.setBorder(new EmptyBorder(0, 0, 6, 0));
        add(wrapper, BorderLayout.NORTH);
        add(deleteProfileButton, BorderLayout.SOUTH);
    }

    public void setCanCustomizeClan(boolean canCustomizeClan) {
        // Added and removed, because the grid keeps a gap for hidden buttons
        wrapper.remove(customizeClanButton);
        if (canCustomizeClan) {
            wrapper.add(customizeClanButton, wrapper.getComponentZOrder(customizeProfileButton) + 1);
        }
        revalidate();
        repaint();
    }

    public void setCanSyncClan(boolean canSyncClan) {
        wrapper.remove(syncClanButton);
        if (canSyncClan) {
            wrapper.add(syncClanButton);
        }
        revalidate();
        repaint();
    }

    private JButton createCustomizeButton(RuneProfilePlugin plugin, CustomizePage page) {
        JButton button = createButton(page.getTitle());
        button.addActionListener(e -> {
            // Every click makes a new link, and only the last one works
            setCustomizeButtonsEnabled(false);
            plugin.openCustomizePageAsync(page).whenComplete((v, ex) -> SwingUtilities.invokeLater(() -> {
                setCustomizeButtonsEnabled(true);
                if (ex == null) return;
                log.warn("Could not open the customize page", ex);
                JOptionPane.showMessageDialog(
                        this,
                        Utils.getApiErrorMessage(ex, "Could not open the page. Please try again."),
                        page.getTitle(),
                        JOptionPane.ERROR_MESSAGE
                );
            }));
        });
        return button;
    }

    private void setCustomizeButtonsEnabled(boolean enabled) {
        customizeProfileButton.setEnabled(enabled);
        customizeClanButton.setEnabled(enabled);
    }

    private JButton createButton(String text) {
        JButton button = new JButton(text);
        button.setPreferredSize(new Dimension(button.getPreferredSize().width, 30));
        return button;
    }
}

