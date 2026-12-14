package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.Test;

public class WatchScheduleTest {
    @Test public void parsesDefaultTable() throws Exception {
        JSONObject o = WatchSchedule.parse(WatchSchedule.DEFAULT_TABLE);
        assertEquals(8, o.getJSONArray("periods").length());
        assertEquals("08:00", o.getJSONArray("periods").getJSONArray(0).getString(0));
        assertEquals("體育", o.getJSONObject("days").getJSONArray("1").getString(2));
        assertEquals("數學A", o.getJSONObject("days").getJSONArray("5").getString(6));
    }

    @Test public void keepsEmptyPeriodsAndPadsHours() throws Exception {
        JSONObject o = WatchSchedule.parse("時間：8:00-8:50，9:10-10:00\n週三: 數學, ");
        assertEquals("08:00", o.getJSONArray("periods").getJSONArray(0).getString(0));
        assertEquals("", o.getJSONObject("days").getJSONArray("3").getString(1));
    }

    @Test public void rejectsBadLines() {
        try { WatchSchedule.parse("一: 國語文"); fail(); } catch (Exception expected) { }
        try { WatchSchedule.parse("時間: 8點"); fail(); } catch (Exception expected) { }
    }
}
