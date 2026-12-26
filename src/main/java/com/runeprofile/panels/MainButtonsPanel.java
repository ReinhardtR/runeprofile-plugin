package com.runeprofile.panels;

import com.runeprofile.RuneProfilePlugin;
import com.runeprofile.data.CustomizePage;
import com.runeprofile.utils.Utils;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;

import javax.inject.Inject;
import javax.swing.*;
import java.awt.*;

@Slf4j
public class MainButtonsPanel extends JPanel {
    @Inject
    public MainButtonsPanel(RuneProfilePlugin plugin, Client client) {
        setLayout(new BorderLayout());
        JPanel wrapper = new JPanel(new GridLayout(0, 1, 0, 6));

        // Update Model
        JButton updateModelButton = createButton("Update Player Model");
        updateModelButton.addActionListener((e) -> plugin.updateModelAsync());
        wrapper.add(updateModelButton);

        // Open Profile
        JButton openProfileButton = createButton("Open Profile");
        openProfileButton.addActionListener(e -> {
            String username = client.getLocalPlayer().getName();
            if (username == null) return;
            Utils.openProfileInBrowser(username);
        });
        wrapper.add(openProfileButton);

        // Customize Profile and Clan
        for (CustomizePage page : CustomizePage.values()) {
            wrapper.add(createCustomizeButton(plugin, page));
        }

        // Delete Profile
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
        wrapper.add(deleteProfileButton);

        add(wrapper, BorderLayout.NORTH);
    }

    private JButton createCustomizeButton(RuneProfilePlugin plugin, CustomizePage page) {
        JButton button = createButton(page.getTitle());
        button.addActionListener(e -> {
            // Every click makes a new link, and only the last one works
            button.setEnabled(false);
            plugin.openCustomizePageAsync(page).whenComplete((v, ex) -> SwingUtilities.invokeLater(() -> {
                button.setEnabled(true);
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

    private JButton createButton(String text) {
        JButton button = new JButton(text);
        button.setPreferredSize(new Dimension(button.getPreferredSize().width, 30));
        return button;
    }
}

