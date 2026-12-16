/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/picadorso2/HushFeed
 */
package app.morphe.extension.tiktok.inbox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Dialog;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.preference.Preference;
import android.preference.PreferenceActivity;
import android.preference.PreferenceScreen;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.tiktok.SettingsContextRule;
import app.morphe.extension.tiktok.SignedInUser;
import app.morphe.extension.tiktok.settings.Settings;
import app.morphe.extension.tiktok.settings.SettingsStatus;
import app.morphe.extension.tiktok.settings.preference.StreakStoryPreference;
import app.morphe.extension.tiktok.settings.preference.categories.InboxPreferenceCategory;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 34)
public class StreakStoryTest {
    @Rule public final SettingsContextRule settingsContext = new SettingsContextRule();

    private static final byte[] MINIMAL_GIF = new byte[] {
            'G', 'I', 'F', '8', '9', 'a',
            1, 0, 1, 0, (byte) 0x80, 0, 0,
            0, 0, 0, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
            '!', (byte) 0xF9, 4, 1, 0, 0, 0, 0,
            ',', 0, 0, 0, 0, 1, 0, 1, 0, 0,
            2, 2, 0x44, 1, 0, ';'
    };

    private Context context;
    private boolean beforeEnabled;

    @SuppressWarnings("deprecation")
    public static final class PageHost extends PreferenceActivity {
        @Override
        public void onCreate(Bundle savedInstanceState) {
            setTheme(android.R.style.Theme_Material_NoActionBar);
            super.onCreate(savedInstanceState);
        }
    }

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        Utils.setContext(context);
        beforeEnabled = SettingsStatus.streakStoryEnabled;
        SignedInUser.idForTests = "7001";
        SignedInUser.nicknameForTests = "Sen";
        SignedInUser.handleForTests = "sen_handle";
        SignedInUser.avatarUrlsForTests = null;
        Settings.HUSHFEED_LANGUAGE.resetToDefault();
    }

    @After
    public void tearDown() {
        SettingsStatus.streakStoryEnabled = beforeEnabled;
        SignedInUser.idForTests = null;
        SignedInUser.nicknameForTests = null;
        SignedInUser.handleForTests = null;
        SignedInUser.avatarUrlsForTests = null;
        Settings.HUSHFEED_LANGUAGE.resetToDefault();
    }

    @Test
    public void loadContactsReadsImUserBaseInfoWithAndWithoutAvatarColumn() {
        File dbFile = context.getDatabasePath("db_im_contact-7001");
        if (dbFile.getParentFile() != null) dbFile.getParentFile().mkdirs();
        if (dbFile.exists()) dbFile.delete();

        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)) {
            db.execSQL("CREATE TABLE IM_USER_BASE_INFO (UID TEXT PRIMARY KEY, NICK_NAME TEXT, UNIQUE_ID TEXT, AVATAR_MEDIUM TEXT, FOLLOW_STATUS INTEGER)");
            db.execSQL("INSERT INTO IM_USER_BASE_INFO VALUES ('91', 'Ayşe', 'ayse_tt', '{\"url_list\":[\"https://cdn.example.invalid/a.jpg\"]}', 2)");
            db.execSQL("INSERT INTO IM_USER_BASE_INFO VALUES ('92', 'Berk', 'berk_dm', 'https://cdn.example.invalid/b.png', 1)");
            // Signed-in user should be skipped
            db.execSQL("INSERT INTO IM_USER_BASE_INFO VALUES ('7001', 'Self', 'self', '', 0)");
        }

        List<StreakStoryAssets.ContactItem> contacts = StreakStoryAssets.loadContacts(context);
        assertEquals(2, contacts.size());
        assertEquals("Ayşe", contacts.get(0).nickname);
        assertEquals("ayse_tt", contacts.get(0).handle);
        assertEquals(List.of("https://cdn.example.invalid/a.jpg"), contacts.get(0).avatarUrls);
        assertEquals("Berk", contacts.get(1).nickname);
        assertEquals(List.of("https://cdn.example.invalid/b.png"), contacts.get(1).avatarUrls);
    }

    @Test
    public void discoverVisualsLoadsGeckoStreakGifAndBuiltinTiers() throws Exception {
        File geckoDir = new File(context.getFilesDir(), "offlineX/im_streak");
        assertTrue(geckoDir.mkdirs() || geckoDir.isDirectory());
        File gifFile = new File(geckoDir, "streak_pet_flame.gif");
        try (FileOutputStream out = new FileOutputStream(gifFile)) {
            out.write(MINIMAL_GIF);
        }

        List<StreakStoryAssets.StreakVisual> visuals = StreakStoryAssets.discoverVisuals(context);
        assertFalse(visuals.isEmpty());
        assertEquals(StreakStoryAssets.SourceKind.GECKO_CACHE, visuals.get(0).sourceKind);
        assertTrue(visuals.get(0).isAnimated());
        assertTrue(visuals.get(0).isGifBytes());

        boolean hasNeon = false;
        for (StreakStoryAssets.StreakVisual visual : visuals) {
            if ("tier:neon".equals(visual.id)) hasNeon = true;
        }
        assertTrue(hasNeon);
        assertEquals(0, StreakStoryAssets.defaultVisualIndex(visuals, 365));
    }

    @Test
    public void renderBitmapProduces916FrameWithTurkishLocalization() {
        Settings.HUSHFEED_LANGUAGE.save("tr");
        StreakStoryRenderer.StoryConfig config = new StreakStoryRenderer.StoryConfig();
        config.selfName = "Deniz";
        config.selfHandle = "deniz";
        config.friendName = "Ece";
        config.friendHandle = "ece";
        config.streakDays = 108;
        config.messageCount = 2450;
        config.subtitle = "Kesintisiz seri";

        Bitmap frame = StreakStoryRenderer.renderBitmap(context, config, 360, 640, 0.25f, 250L);
        assertNotNull(frame);
        assertEquals(360, frame.getWidth());
        assertEquals(640, frame.getHeight());
        frame.recycle();
    }

    @Test
    @SuppressWarnings("deprecation")
    public void inboxPreferenceShowsRowOnlyWhenEnabledAndOpensStudioDialog() {
        Settings.HUSHFEED_LANGUAGE.save("tr");
        try (var controller = Robolectric.buildActivity(PageHost.class).setup()) {
            PageHost activity = controller.get();
            Utils.setContext(activity);

            SettingsStatus.streakStoryEnabled = false;
            PreferenceScreen without = activity.getPreferenceManager().createPreferenceScreen(activity);
            new InboxPreferenceCategory(activity, without);
            assertNull(without.findPreference(StreakStoryPreference.KEY));

            SettingsStatus.enableStreakStory();
            assertTrue(InboxPreferenceCategory.isAvailable());
            PreferenceScreen with = activity.getPreferenceManager().createPreferenceScreen(activity);
            new InboxPreferenceCategory(activity, with);
            Preference pref = with.findPreference(StreakStoryPreference.KEY);
            assertTrue(pref instanceof StreakStoryPreference);
            assertEquals("Seri hikayesi oluştur", pref.getTitle().toString());

            assertTrue(pref.getOnPreferenceClickListener().onPreferenceClick(pref));
            Dialog dialog = ShadowDialog.getLatestDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            dialog.dismiss();
            ShadowDialog.reset();
        }
    }
}
