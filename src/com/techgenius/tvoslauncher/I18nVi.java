package com.techgenius.tvoslauncher;

import android.content.Context;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Legacy Vietnamese lookups and patterns backed by Android resources. */
final class I18nVi {
    private I18nVi() { }

    private static Map<String, Integer> dictionaryIds;

    static synchronized String dictionaryString(Context c, String key) {
        if (dictionaryIds == null)
            dictionaryIds = I18n.loadLegacyIndex(c, R.array.legacy_vi_keys, R.array.legacy_vi_values);
        Integer id = dictionaryIds.get(key);
        return id != null ? I18n.resourceString(c, id) : null;
    }

    static String dynamic(Context c, String en) {
        if (en == null || en.isEmpty()) return null;
        Matcher closed = CLOSED.matcher(en);
        if (closed.matches()) {
            // Vietnamese uses the same plural form for every quantity.
            return I18n.resourceQuantityString(c, closed.group(2) != null
                            ? R.plurals.message_closed_apps_freed : R.plurals.message_closed_apps,
                    0, closed.group(1), closed.group(2));
        }
        for (Rule rule : DynamicRules.ALL) {
            Matcher matcher = rule.pattern.matcher(en);
            if (!matcher.matches()) continue;
            int groups = matcher.groupCount();
            Object[] args = new Object[groups + (rule.dictionaryKey != null ? 1 : 0)];
            for (int i = 0; i < groups; i++) {
                String value = matcher.group(i + 1);
                if (rule.translatedGroup == i + 1 && value != null) {
                    String translated = dictionaryString(c, value);
                    if (translated == null) translated = dynamic(c, value);
                    if (translated != null) value = translated;
                }
                args[i] = value != null ? value : "";
            }
            if (rule.dictionaryKey != null) {
                String value = dictionaryString(c, rule.dictionaryKey);
                args[groups] = value != null ? value : rule.dictionaryKey;
            }
            return I18n.resourceString(c, rule.resourceId, args);
        }
        return null;
    }

    private static final Pattern CLOSED = Pattern.compile("Closed (\\d+) apps?(?: \u00b7 freed (\\d+) MB)?");

    private static final class Rule {
        final Pattern pattern;
        final int resourceId;
        final int translatedGroup;
        final String dictionaryKey;

        Rule(String regex, int resourceId, int translatedGroup, String dictionaryKey) {
            this.pattern = Pattern.compile(regex, Pattern.DOTALL);
            this.resourceId = resourceId;
            this.translatedGroup = translatedGroup;
            this.dictionaryKey = dictionaryKey;
        }
    }

    private static final class DynamicRules {
        static final Rule[] ALL = {
            new Rule("You are up to date \\(v(.+)\\)", R.string.message_update_current, 0, null),
            new Rule("A new version of tvOS Launcher is available on GitHub\\.\nCurrent version: v(.+?)  \u2192  New version: v(.+?)\n\n(.*)", R.string.message_update_available_details, 0, null),
            new Rule("Changelog \u2014 v(.+)", R.string.message_update_changelog, 0, null),
            new Rule("Downloading update v(.+)\u2026", R.string.message_update_downloading, 0, null),
            new Rule("Installing update v(.+) automatically via ADB\u2026", R.string.message_update_installing_adb, 0, null),
            new Rule("Removed remap for (.+)\\.", R.string.button_remap_removed, 1, null),
            new Rule("Done \\((\\d+) apps disabled\\)", R.string.cyt_summary_done, 0, null),
            new Rule("Not done \\((\\d+)/(\\d+) disabled\\)", R.string.cyt_summary_not_done, 0, null),
            new Rule("Model: (.*)", R.string.message_model_1_s, 0, null),
            new Rule("Product: (.*)", R.string.message_product_1_s, 0, null),
            new Rule("Board/Device: (.*)", R.string.message_board_device_1_s, 0, null),
            new Rule("Brand/OEM: (.*)", R.string.cyt_brand_oem, 0, null),
            new Rule("(\\d+)/(\\d+) OEM pkgs: (.*)", R.string.cyt_oem_package_match, 0, null),
            new Rule("OEM family: (.*)", R.string.message_oem_family_1_s, 0, null),
            new Rule("(\\d+)/(\\d+) apps \\((.*)\\)", R.string.cyt_package_match_reason, 3, null),
            new Rule("Exact TV model found and selected automatically:\n\n\u2022 (.*)", R.string.legacy_he_dynamic_09aabeb4c03e, 0, null),
            new Rule("Choose Closest TV Model \u2014 (.*)", R.string.message_choose_closest_tv_model_1_s, 0, null),
            new Rule("Models with Similar System Apps \\((\\d+) apps scanned\\)", R.string.cyt_similar_apps_scanned, 0, null),
            new Rule("All TV Models \\((\\d+)\\)", R.string.cyt_all_tv_models, 0, null),
            new Rule("Search: \"(.*)\" \\((\\d+)\\)", R.string.cyt_model_search, 0, null),
            new Rule("All disabled \\((\\d+)\\)", R.string.legacy_he_dynamic_82314871b94c, 0, null),
            new Rule("(\\d+) active / (\\d+) found \u203a", R.string.legacy_he_dynamic_f9b11dd83db2, 0, null),
            new Rule("(.+) \\((.+)\\) is a critical system service required for your TV remote and Bluetooth connectivity\\.\n\nIt cannot be disabled under any circumstances\\.", R.string.cyt_critical_service_warning, 0, null),
            new Rule("(.+) \\((.+)\\) is a core system package\\.\n\nDisabling it may break system settings, TV inputs, or cause instability\\. Disable anyway\\?", R.string.cyt_core_package_warning, 0, null),
            new Rule("(.+) is a protected core system package and cannot be disabled automatically\\.", R.string.cyt_protected_package, 0, null),
            new Rule("Checking installed packages and Wi-Fi status over ADB for (.+)\u2026", R.string.cyt_checking_model_wifi, 0, null),
            new Rule("Checking installed packages over ADB for (.+)\u2026", R.string.cyt_checking_model, 0, null),
            new Rule("None of the packages listed in (.+) \\((.+)\\) are installed on this TV\\.\n\nWould you like to scan your TV's installed apps over ADB to find the closest matching TV model\\?", R.string.cyt_no_model_packages_scan, 0, null),
            new Rule("None of the packages listed in (.+) are installed on this TV\\.", R.string.cyt_no_model_packages, 0, null),
            new Rule("Select Apps to Disable \u2014 (.+) \\((\\d+) found\\)", R.string.cyt_select_apps_for_model, 0, null),
            new Rule("Starting ADB debloat for (\\d+) packages\u2026", R.string.cyt_starting_disable, 0, null),
            new Rule("Disabling \\((\\d+)/(\\d+)\\):\n(.*)", R.string.cyt_disabling_progress, 0, null),
            new Rule("Successfully disabled (\\d+) packages for (.+)\\.\n\n\u2022 Saved disabled app list \\((\\d+) apps\\) for one-tap Restore\\.\n\u2022 Flushed package state to disk \\(sync\\)\\.", R.string.cyt_disabled_for_model, 0, null),
            new Rule("Disabled Apps \\((\\d+) \u2014 Tap an app to re-enable\\)", R.string.cyt_disabled_apps, 0, null),
            new Rule("Found saved disabled-app data \\((\\d+) packages\\)\\.\n\nRe-enable all (\\d+) saved packages over ADB\\?", R.string.legacy_he_dynamic_5cacc9d910db, 0, null),
            new Rule("Restore Saved \\((\\d+)\\)", R.string.cyt_restore_saved, 0, null),
            new Rule("Restore Model List \\((\\d+)\\)", R.string.cyt_restore_model_list, 0, null),
            new Rule("No saved disabled-app list was found\\.\n\nRestore will use your selected TV model \\((.+)\\) and re-enable its (\\d+) packages over ADB\\.", R.string.cyt_restore_model_confirmation, 0, null),
            new Rule("Restore \\((\\d+) pkgs\\)", R.string.cyt_restore_package_count, 0, null),
            new Rule("Re-enabling (\\d+) packages over ADB\u2026", R.string.cyt_starting_restore, 0, null),
            new Rule("Enabling \\((\\d+)/(\\d+)\\):\n(.*)", R.string.cyt_enabling_progress, 0, null),
            new Rule("Re-enabled (\\d+) packages on this TV and flushed state to disk \\(sync\\)\\.", R.string.cyt_restore_success, 0, null),
            new Rule("Added custom wallpaper #(\\d+)\\.", R.string.legacy_he_dynamic_15b45c924e73, 0, null),
            new Rule("Added favorite team: (.+)", R.string.football_favorite_team_added, 0, null),
            new Rule("No image files \\((.+)\\) in this folder", R.string.folder_no_image_files, 0, null),
            new Rule("Select this folder & shuffle \\((\\d+) images\\)", R.string.folder_select_shuffle_count, 0, null),
            new Rule("Your current tvOS Launcher settings have been saved to:\n\n(.*)", R.string.message_your_current_tvos_launcher_settings_have_been_sa, 0, null),
            new Rule("Could not write to Download/([^\n]+)(\n\n.*?)?\n\nPlease allow storage access and try again\\.", R.string.legacy_he_dynamic_f6e850b4f2e6, 0, null),
            new Rule("Restore from Download/(.+)", R.string.settings_restore_from_download, 0, null),
            new Rule("Restore from this folder \\((.+)\\)", R.string.settings_restore_from_folder, 0, null),
            new Rule("Settings were successfully restored from:\n(.*)", R.string.settings_restored_from_path, 0, null),
            new Rule("Could not restore settings from:\n(.*)", R.string.settings_restore_failed_from_path, 0, null),
            new Rule("Folder shuffle enabled: (.+)", R.string.folder_shuffle_enabled, 0, null),
            new Rule("Lock Screen folder shuffle enabled: (.+)", R.string.lock_folder_shuffle_enabled, 0, null),
            new Rule("Custom (\\d+)", R.string.scene_custom_number, 0, null),
            new Rule("Can't open (.+)", R.string.message_cannot_open_app, 0, null),
            new Rule("Can't switch to (.+)", R.string.message_cannot_switch_input, 0, null),
            new Rule("(.+) moved to Other Apps", R.string.message_app_moved_to_other_apps, 0, null),
            new Rule("(.+) hidden \\(Settings > Apps > Hidden apps\\)", R.string.message_app_hidden, 0, null),
            new Rule("(.+) is back on Home", R.string.message_app_back_home, 0, null),
            new Rule("(.+) restored to Home Screen\\.", R.string.message_app_restored_home, 0, null),
            new Rule("(.+) is not installed on this TV", R.string.message_app_not_installed, 0, null),
            new Rule("Delete \u201c(.+)\u201d\\?", R.string.message_delete_profile, 0, null),
            new Rule("Move (.+)  \u00b7  Left/Right, OK when done", R.string.dock_move_tooltip, 0, null),
            new Rule("Off in (\\d+) min", R.string.message_sleep_off_in_minutes, 0, null),
            new Rule("(\\d+) min left", R.string.remaining_minutes, 0, null),
            new Rule("(\\d+) h (\\d+) min left", R.string.remaining_hours_minutes, 0, null),
            new Rule("Removed (.+)", R.string.message_removed, 0, null),
            new Rule("(\\d+) min ago", R.string.news_age_minutes, 0, null),
            new Rule("(\\d+) h ago", R.string.news_age_hours, 0, null),
            new Rule("(\\d+) days ago", R.string.legacy_he_dynamic_5b540d791476, 0, null),
            new Rule("(\\d+)% used \u00b7 Recent Apps", R.string.legacy_he_dynamic_703dfc96737f, 0, "Recent Apps"),
            new Rule("(\\d+)% used \u00b7 Clean", R.string.legacy_he_dynamic_699b3b53a882, 0, "Clean"),
            new Rule("RAM (.+) used of (.+)", R.string.legacy_he_dynamic_92ea28b4da86, 0, null),
            new Rule("\u25b6  Open in (.+)", R.string.search_open_in, 0, null),
            new Rule("Get (.+)", R.string.search_get_app, 0, null),
            new Rule("To sign in, focus the (.+) tile on the Home screen and scan the QR code\\.", R.string.message_cloud_sign_in_instructions, 0, null),
            new Rule("Sign out of (.+)\\?", R.string.message_cloud_sign_out_question, 0, null),
            new Rule("Continue watching on the dock will stop showing your (.+) titles\\. The (.+) app itself stays signed in\\.", R.string.legacy_he_dynamic_b61dee1514f6, 0, null),
            new Rule("Signed out of (.+)\\.", R.string.message_cloud_signed_out, 0, null),
            new Rule("Sign in to (.+)", R.string.message_cloud_sign_in, 0, null),
            new Rule("Couldn't reach (.+)\\. Focus the tile again to retry\\.", R.string.message_cloud_unreachable_retry, 0, null),
            new Rule("Couldn't reach (.+)", R.string.message_cloud_unreachable, 0, null),
            new Rule("Dock size set to (\\d+)%\\.", R.string.dock_size_changed, 0, null),
            new Rule("Switch to (.+)", R.string.profile_switch_to, 0, null),
            new Rule("No direct model name match for (.+)\\. Use Scan Installed System Apps via ADB above to find the closest TV profile\\.", R.string.cyt_no_direct_model, 0, null),
            new Rule("Selected model: (.+)", R.string.cyt_selected_model, 0, null),
            new Rule("CLOSEST MATCHES \\((\\d+) APPS SCANNED\\)", R.string.cyt_closest_matches_scanned, 0, null),
            new Rule("PAGE (\\d+) OF (\\d+) \\((\\d+)\u2013(\\d+) OF (\\d+)\\)", R.string.cyt_page_range, 0, null),
            new Rule("MODELS \\((\\d+)\\)", R.string.cyt_models_count, 0, null),
            new Rule("Page (\\d+) of (\\d+)", R.string.cyt_page_number, 0, null),
            new Rule("\u2705 Disable Selected Packages \\((\\d+)\\)", R.string.cyt_disable_selected_packages, 0, null),
            new Rule("PACKAGES ON THIS TV \\((\\d+)\\)", R.string.cyt_packages_on_tv, 0, null),
            new Rule("INSTALLED SYSTEM LAUNCHERS ON THIS TV \\((\\d+)\\)", R.string.legacy_he_dynamic_edecd490aeae, 0, null),
            new Rule("All \\((\\d+)\\)", R.string.cyt_all_count, 0, null),
            new Rule("ALL SYSTEM APPS \\((\\d+) \u2014 TAP TO DISABLE / ENABLE\\)", R.string.cyt_all_system_apps, 0, null),
            new Rule("Restore All Saved Packages \\((\\d+)\\)", R.string.cyt_restore_all_saved_packages, 0, null),
            new Rule("Restore Saved Disabled Apps \\((\\d+) packages\\)", R.string.cyt_restore_saved_disabled_apps, 0, null),
            new Rule("Restore Selected Model Profile \\((.+) \u2014 (\\d+) packages\\)", R.string.cyt_restore_selected_model, 0, null),
            new Rule("Re-enable all packages in (.+)", R.string.cyt_reenable_model_packages, 0, null),
            new Rule("No place found for \u201c(.+)\u201d\\.", R.string.message_no_place_found, 0, null),
            new Rule("Location set to (.+)\\.", R.string.message_location_set, 0, null),
            new Rule("1\\. Open TV Settings \u2192 System \u2192 About and click Build 7 times to unlock Developer Options\\.\n2\\. Open Settings \u2192 System \u2192 Developer Options and enable USB Debugging / Network Debugging\\.\n3\\. Return here and select Grant Permissions Now \\(ADB port 5555 will be closed automatically right after setup\\)\\.", R.string.setup_adb_close_steps, 0, null),
            new Rule("1\\. Open TV Settings \u2192 System \u2192 About and click Build 7 times to unlock Developer Options\\.\n2\\. Open Settings \u2192 System \u2192 Developer Options and enable USB Debugging / Network Debugging\\.\n3\\. Return here and select Grant Permissions Now \\(ADB will remain enabled for CleanYourTV\\)\\.", R.string.setup_adb_keep_steps, 0, null),
            new Rule("Move (.+)", R.string.legacy_vi_dynamic_move, 0, null),
            new Rule("(\\d+) minutes?", R.string.legacy_vi_dynamic_minutes, 0, null),
            new Rule("(\\d+) seconds?", R.string.legacy_vi_dynamic_seconds, 0, null),
            new Rule("(\\d+) hours?", R.string.legacy_vi_dynamic_hours, 0, null),
            new Rule("Downloaded \\((\\d+) TV models ready\\)", R.string.message_downloaded_1_s_tv_models_ready, 0, null),
            new Rule("1 model kept \\((.+)\\) \u00b7 Tap to download all", R.string.cyt_one_model_kept, 0, null),
            new Rule("\u26a0\ufe0f Selected TV files missing \\((.+)\\) \u2014 Download CleanYourTV again", R.string.message_selected_tv_files_missing_1_s_download_cleanyour, 0, null),
            new Rule("Persistent ADB Mode \\(Keep port (\\d+) open\\)", R.string.message_persistent_adb_mode_keep_port_1_s_open, 0, null),
            new Rule("Connected & Paired \\(Port (\\d+) Open\\)", R.string.message_connected_paired_port_1_s_open, 0, null),
            new Rule("Port (\\d+) Open \u00b7 Ready to Pair", R.string.message_port_1_s_open_ready_to_pair, 0, null),
        };
    }
}
