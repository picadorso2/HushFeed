/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.inbox;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.tiktok.settings.Settings;
import app.morphe.extension.tiktok.settings.SettingsStatus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class LocalStreaksTest {
    private static final String UID_A = "111";
    private static final String UID_B = "222";
    private static final String CONV_DM = "0:1:111:333";
    private static final String CONV_ZERO = "0:1:111:444";
    private static final String CONV_GROUP = "777888999";

    private long nowMs;
    private String today;
    private boolean prevEnabled;

    @Before
    public void setUp() {
        Utils.setContext(RuntimeEnvironment.getApplication());
        prevEnabled = SettingsStatus.localStreaksEnabled;
        SettingsStatus.localStreaksEnabled = true;
        Settings.LOCAL_STREAKS.resetToDefault();
        Settings.LOCAL_STREAKS_DATA.resetToDefault();
        LocalStreaks.resetForTests();
        nowMs = 1_766_600_000_000L; // ~2025-12-24
        today = "2026-12-24";
        LocalStreaks.signedInUidForTests = UID_A;
        LocalStreaks.milestoneLevelsForTests = new int[]{3, 10, 30, 100, 200};
        LocalStreaks.clock = new LocalStreaks.Clock() {
            @Override public long nowMillis() { return nowMs; }
            @Override public String today() { return today; }
        };
    }

    @After
    public void tearDown() {
        LocalStreaks.resetForTests();
        Settings.LOCAL_STREAKS.resetToDefault();
        Settings.LOCAL_STREAKS_DATA.resetToDefault();
        SettingsStatus.localStreaksEnabled = prevEnabled;
    }

    @Test
    public void resolveLevelMapsMilestonesCorrectly() {
        int[] levels = {3, 10, 30, 100, 200};
        assertEquals(0, LocalStreaks.resolveLevel(0, levels));
        assertEquals(0, LocalStreaks.resolveLevel(1, levels));
        assertEquals(0, LocalStreaks.resolveLevel(2, levels));
        assertEquals(3, LocalStreaks.resolveLevel(3, levels));
        assertEquals(3, LocalStreaks.resolveLevel(9, levels));
        assertEquals(10, LocalStreaks.resolveLevel(10, levels));
        assertEquals(10, LocalStreaks.resolveLevel(29, levels));
        assertEquals(30, LocalStreaks.resolveLevel(30, levels));
        assertEquals(30, LocalStreaks.resolveLevel(99, levels));
        assertEquals(100, LocalStreaks.resolveLevel(100, levels));
        assertEquals(100, LocalStreaks.resolveLevel(199, levels));
        assertEquals(200, LocalStreaks.resolveLevel(200, levels));
        assertEquals(200, LocalStreaks.resolveLevel(500, levels));
        assertEquals(200, LocalStreaks.resolveLevel(1000, levels));
    }

    @Test
    public void activeRealStreakTracksDeltaWithoutMutatingOriginal() throws Exception {
        long nowSec = nowMs / 1000L;
        com.ss.android.ugc.aweme.im.streak.api.StreakData real =
                new com.ss.android.ugc.aweme.im.streak.api.StreakData(
                        1, CONV_DM, "srv1", "UTC",
                        nowSec - 100, nowSec + 3600, nowSec + 7200, nowSec + 3600,
                        30, Collections.emptyList(), 0L, 0, 0,
                        0, 30, Collections.singletonList(1L), nowSec,
                        "log", "uuid1", "v1", "server", "chat"
                );
        // Save override 500 when real is 30 -> synthetic = false, baseReal = 30, baseFake = 500.
        LocalStreaks.Entry saved = new LocalStreaks.Entry(500, 30, 30, false, "", nowMs);
        Settings.LOCAL_STREAKS_DATA.save(
                LocalStreaks.formatJson(Collections.singletonMap(UID_A, Collections.singletonMap(CONV_DM, saved)))
        );

        Object out = LocalStreaks.apply(CONV_DM, real);
        assertNotSame(real, out);
        assertEquals(30, real.streak); // Original untouched.
        assertEquals(Integer.valueOf(30), real.level);
        assertEquals("UTC", real.timeZoneId);
        assertEquals(500, fieldInt(out, "streak"));
        assertEquals(Integer.valueOf(200), fieldObj(out, "level"));
        assertNull(fieldObj(out, "timeZoneId"));
        assertNull(fieldObj(out, "dayBeginArray"));

        // Next day with no message (real still 30): stays fixed at 500.
        today = "2026-12-25";
        Object nextDayIdle = LocalStreaks.apply(CONV_DM, real);
        assertEquals(500, fieldInt(nextDayIdle, "streak"));

        // Message sent & TikTok updates real 30 -> 31: becomes 501.
        com.ss.android.ugc.aweme.im.streak.api.StreakData real31 = real.copyWithDays(31, 30);
        Object updated = LocalStreaks.apply(CONV_DM, real31);
        assertEquals(501, fieldInt(updated, "streak"));
        assertEquals(Integer.valueOf(200), fieldObj(updated, "level"));
    }

    @Test
    public void zeroStreakCreatesSyntheticAndIncrementsOncePerDayOnSend() {
        assertTrue(LocalStreaks.saveOverride(CONV_ZERO, 500));
        Object synthetic = LocalStreaks.apply(CONV_ZERO, null);
        assertNotNull(synthetic);
        assertEquals(500, fieldInt(synthetic, "streak"));
        assertEquals(Integer.valueOf(200), fieldObj(synthetic, "level"));
        assertEquals(1, fieldInt(synthetic, "convType"));
        assertNotNull(fieldObj(synthetic, "userStreak"));

        // Send first message today: 500 -> 501.
        LocalStreaks.onMessageSent(CONV_ZERO);
        Object afterFirst = LocalStreaks.apply(CONV_ZERO, null);
        assertEquals(501, fieldInt(afterFirst, "streak"));

        // Send more messages same day: stays 501.
        LocalStreaks.onMessageSent(CONV_ZERO);
        LocalStreaks.onMessageSent(CONV_ZERO);
        assertEquals(501, fieldInt(LocalStreaks.apply(CONV_ZERO, null), "streak"));

        // Next day, NO message: stays fixed at 501.
        today = "2026-12-25";
        assertEquals(501, fieldInt(LocalStreaks.apply(CONV_ZERO, null), "streak"));

        // Following day, message sent: 501 -> 502.
        today = "2026-12-26";
        LocalStreaks.onMessageSent(CONV_ZERO);
        assertEquals(502, fieldInt(LocalStreaks.apply(CONV_ZERO, null), "streak"));

        // Real streak arrives at 1 while synthetic is 502: anchors without double counting!
        long nowSec = nowMs / 1000L;
        com.ss.android.ugc.aweme.im.streak.api.StreakData real1 =
                new com.ss.android.ugc.aweme.im.streak.api.StreakData(
                        1, CONV_ZERO, "srv2", null,
                        nowSec - 60, nowSec + 3600, nowSec + 7200, nowSec + 3600,
                        1, Collections.emptyList(), 0L, 0, 0,
                        0, 0, null, nowSec, "", "u", "", "server", ""
                );
        assertEquals(502, fieldInt(LocalStreaks.apply(CONV_ZERO, real1), "streak"));
        // Next real step 1 -> 2 becomes 503.
        assertEquals(503, fieldInt(LocalStreaks.apply(CONV_ZERO, real1.copyWithDays(2, 0)), "streak"));
    }

    @Test
    public void realStreakDropAnchorsCountInsteadOfSubtracting() {
        long nowSec = nowMs / 1000L;
        LocalStreaks.Entry saved = new LocalStreaks.Entry(500, 30, 31, false, "", nowMs);
        Settings.LOCAL_STREAKS_DATA.save(
                LocalStreaks.formatJson(Collections.singletonMap(UID_A, Collections.singletonMap(CONV_DM, saved)))
        );
        // Real dropped from 31 back to 1 (restarted streak): displayed stays 501, then 1->2 becomes 502.
        com.ss.android.ugc.aweme.im.streak.api.StreakData restarted =
                new com.ss.android.ugc.aweme.im.streak.api.StreakData(
                        1, CONV_DM, "srv3", null,
                        nowSec - 60, nowSec + 3600, nowSec + 7200, nowSec + 3600,
                        1, Collections.emptyList(), 0L, 0, 0,
                        0, 0, null, nowSec, "", "u", "", "server", ""
                );
        assertEquals(501, fieldInt(LocalStreaks.apply(CONV_DM, restarted), "streak"));
        assertEquals(502, fieldInt(LocalStreaks.apply(CONV_DM, restarted.copyWithDays(2, 0)), "streak"));
    }

    @Test
    public void uidScopingAndDisableAndReset() {
        assertTrue(LocalStreaks.saveOverride(CONV_GROUP, 30));
        Object group = LocalStreaks.apply(CONV_GROUP, null);
        assertEquals(2, fieldInt(group, "convType"));
        assertEquals(30, fieldInt(group, "streak"));
        assertEquals(Integer.valueOf(30), fieldObj(group, "level"));

        // Different account sees nothing.
        LocalStreaks.signedInUidForTests = UID_B;
        assertFalse(LocalStreaks.hasOverride(CONV_GROUP));
        assertNull(LocalStreaks.apply(CONV_GROUP, null));

        // Switching back, turning off setting returns real untouched.
        LocalStreaks.signedInUidForTests = UID_A;
        assertTrue(LocalStreaks.hasOverride(CONV_GROUP));
        Settings.LOCAL_STREAKS.save(false);
        assertFalse(LocalStreaks.hasOverride(CONV_GROUP));
        assertNull(LocalStreaks.apply(CONV_GROUP, null));

        Settings.LOCAL_STREAKS.save(true);
        assertTrue(LocalStreaks.clearOverride(CONV_GROUP));
        assertFalse(LocalStreaks.hasOverride(CONV_GROUP));
    }

    @Test
    public void invalidInputsAreRejected() {
        assertFalse(LocalStreaks.saveOverride(CONV_DM, 0));
        assertFalse(LocalStreaks.saveOverride(CONV_DM, -5));
        assertFalse(LocalStreaks.saveOverride(CONV_DM, 100_000));
        assertFalse(LocalStreaks.saveOverride("", 50));
        assertFalse(LocalStreaks.hasOverride(CONV_DM));
    }

    @Test
    public void realStreakUnchangedWhenNoOverrideExists() {
        long nowSec = nowMs / 1000L;
        com.ss.android.ugc.aweme.im.streak.api.StreakData real =
                new com.ss.android.ugc.aweme.im.streak.api.StreakData(
                        1, CONV_DM, "srv", "UTC",
                        nowSec - 60, nowSec + 3600, nowSec + 7200, nowSec + 3600,
                        12, Collections.emptyList(), 0L, 0, 0,
                        0, 10, null, nowSec, "", "u", "", "server", ""
                );
        assertSame(real, LocalStreaks.apply(CONV_DM, real));
    }

    @Test
    public void longPressMenuAppendsPopoverAndSheetRowsAndClearsPendingId() throws Exception {
        java.util.ArrayList<Object> popoverRows = new java.util.ArrayList<>();
        java.util.ArrayList<Object> sheetRows = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger popoverClicks = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> seenTitle = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger seenIcon = new java.util.concurrent.atomic.AtomicInteger();

        LocalStreaks.menuRowsForTests = new LocalStreaks.MenuRows() {
            @Override public String convId(Object info) { return info instanceof String ? (String) info : null; }
            @Override public int icon() { return 42; }
            @Override public Object popoverRow(String title, int iconRes, Object onClickFn0) {
                seenTitle.set(title);
                seenIcon.set(iconRes);
                return onClickFn0;
            }
            @Override public Object sheetRow(String title, int iconRes, android.view.View.OnClickListener listener) {
                seenTitle.set(title);
                seenIcon.set(iconRes);
                return listener;
            }
        };

        // Disabled -> no row added.
        Settings.LOCAL_STREAKS.save(false);
        LocalStreaks.captureLongPress(CONV_ZERO);
        LocalStreaks.appendPopoverRow(RuntimeEnvironment.getApplication(), popoverRows);
        assertTrue(popoverRows.isEmpty());

        // Enabled -> popover row added and consumed (second call without capture adds nothing).
        Settings.LOCAL_STREAKS.save(true);
        LocalStreaks.captureLongPress(CONV_ZERO);
        LocalStreaks.appendPopoverRow(RuntimeEnvironment.getApplication(), popoverRows);
        assertEquals(1, popoverRows.size());
        assertEquals("Edit local streak", seenTitle.get());
        assertEquals(42, seenIcon.get());
        LocalStreaks.appendPopoverRow(RuntimeEnvironment.getApplication(), popoverRows);
        assertEquals(1, popoverRows.size());

        // Action sheet row added and carries a non-null OnClickListener.
        LocalStreaks.captureLongPress(CONV_GROUP);
        LocalStreaks.appendActionSheetRow(RuntimeEnvironment.getApplication(), sheetRows);
        assertEquals(1, sheetRows.size());
        assertTrue(sheetRows.get(0) instanceof android.view.View.OnClickListener);
        LocalStreaks.appendActionSheetRow(RuntimeEnvironment.getApplication(), sheetRows);
        assertEquals(1, sheetRows.size());

        // Function0 proxy invokes action and returns Boolean.TRUE for popover dismiss.
        Runnable run = popoverClicks::incrementAndGet;
        Object fn0 = LocalStreaks.function0Click(DummyFunction0.class, Boolean.TRUE, run);
        assertSame(Boolean.TRUE, ((DummyFunction0) fn0).invoke());
        assertEquals(1, popoverClicks.get());
    }

    public interface DummyFunction0 {
        Object invoke();
    }

    private static int fieldInt(Object target, String name) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.getInt(target);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static Object fieldObj(Object target, String name) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
