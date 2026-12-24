/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package com.ss.android.ugc.aweme.im.streak.api;

import java.util.List;

/** Minimal JVM test fixture matching TikTok 48.2.3's unobfuscated StreakData constructor and fields. */
public final class StreakData {
    public final int convType;
    public final String convId;
    public final String serverMsgId;
    public final String timeZoneId;
    public final long activeStart;
    public final long activeBefore;
    public final long endAt;
    public final long remindAt;
    public final int streak;
    public final List<?> userStreak;
    public final long restoreAvailableTime;
    public final int remainRestoreCnt;
    public final int totalRestoreCntThisWindow;
    public final Integer cmdType;
    public final Integer level;
    public final List<Long> dayBeginArray;
    public final long createTime;
    public final String logId;
    public final String uuid;
    public final String version;
    public final String source;
    public final String msgScene;

    public StreakData(
            int convType, String convId, String serverMsgId, String timeZoneId,
            long activeStart, long activeBefore, long endAt, long remindAt,
            int streak, List<?> userStreak, long restoreAvailableTime, int remainRestoreCnt,
            int totalRestoreCntThisWindow, Integer cmdType, Integer level, List<Long> dayBeginArray,
            long createTime, String logId, String uuid, String version, String source, String msgScene
    ) {
        this.convType = convType;
        this.convId = convId;
        this.serverMsgId = serverMsgId;
        this.timeZoneId = timeZoneId;
        this.activeStart = activeStart;
        this.activeBefore = activeBefore;
        this.endAt = endAt;
        this.remindAt = remindAt;
        this.streak = streak;
        this.userStreak = userStreak;
        this.restoreAvailableTime = restoreAvailableTime;
        this.remainRestoreCnt = remainRestoreCnt;
        this.totalRestoreCntThisWindow = totalRestoreCntThisWindow;
        this.cmdType = cmdType;
        this.level = level;
        this.dayBeginArray = dayBeginArray;
        this.createTime = createTime;
        this.logId = logId;
        this.uuid = uuid;
        this.version = version;
        this.source = source;
        this.msgScene = msgScene;
    }

    public StreakData copyWithDays(int newStreak, int newLevel) {
        return new StreakData(
                convType, convId, serverMsgId, timeZoneId,
                activeStart, activeBefore, endAt, remindAt,
                newStreak, userStreak, restoreAvailableTime, remainRestoreCnt,
                totalRestoreCntThisWindow, cmdType, newLevel, dayBeginArray,
                createTime, logId, uuid, version, source, msgScene
        );
    }
}
