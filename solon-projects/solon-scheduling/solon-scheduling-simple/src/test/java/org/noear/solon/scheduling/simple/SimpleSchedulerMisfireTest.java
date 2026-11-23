package org.noear.solon.scheduling.simple;

import org.junit.jupiter.api.Test;
import org.noear.solon.core.handle.Context;
import org.noear.solon.scheduling.ScheduledAnno;
import org.noear.solon.scheduling.scheduled.JobHolder;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 错过触发（misfire）的处理测试，策略同 Quartz CronTrigger 默认（issue #441）
 */
public class SimpleSchedulerMisfireTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private SimpleScheduler build(String cron, AtomicInteger counter) {
        ScheduledAnno anno = new ScheduledAnno().cron(cron).zone(ZONE.getId());
        JobHolder jobHolder = new JobHolder(null, "test", anno, null) {
            @Override
            public void handle(Context ctx) {
                counter.incrementAndGet();
            }
        };
        return new SimpleScheduler(jobHolder);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void invoke(Object target, String name) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(target);
    }

    /**
     * 系统时间前跳（1970 -> 当前）：超过阈值，只补跑一次，并从当前时间推算下次
     */
    @Test
    public void case_clockJumpForward() throws Exception {
        AtomicInteger counter = new AtomicInteger();
        SimpleScheduler scheduler = build("0 0 23 * * ?", counter);

        setField(scheduler, "nextTime", new Date(ZonedDateTime.of(1970, 1, 1, 23, 0, 0, 0, ZONE).toInstant().toEpochMilli()));

        invoke(scheduler, "runAsCron");

        Date nextTime = (Date) getField(scheduler, "nextTime");
        assertTrue(nextTime.getTime() > System.currentTimeMillis());
        assertTrue(nextTime.getTime() - System.currentTimeMillis() <= 24 * 3600 * 1000L);

        //后续检查不再触发
        for (int i = 0; i < 10; i++) {
            invoke(scheduler, "runAsCron");
        }

        Thread.sleep(500);
        assertEquals(1, counter.get());
    }

    /**
     * 延迟超过阈值（如长时间停顿）：只补跑一次，并从当前时间推算下次
     */
    @Test
    public void case_lateBeyondThreshold() throws Exception {
        AtomicInteger counter = new AtomicInteger();
        SimpleScheduler scheduler = build("0 0 * * * ?", counter);

        long now = System.currentTimeMillis();
        setField(scheduler, "nextTime", new Date(now - 3 * 3600 * 1000L));

        for (int i = 0; i < 10; i++) {
            invoke(scheduler, "runAsCron");
        }

        Date nextTime = (Date) getField(scheduler, "nextTime");
        assertTrue(nextTime.getTime() > System.currentTimeMillis());

        Thread.sleep(500);
        assertEquals(1, counter.get());
    }

    /**
     * 延迟未超过阈值（如短暂 GC 停顿）：保持逐个补跑
     */
    @Test
    public void case_lateWithinThreshold() throws Exception {
        AtomicInteger counter = new AtomicInteger();
        SimpleScheduler scheduler = build("* * * * * ?", counter);

        long now = System.currentTimeMillis();
        setField(scheduler, "nextTime", new Date(now - 3_500));

        for (int i = 0; i < 10; i++) {
            invoke(scheduler, "runAsCron");
        }

        Thread.sleep(500);
        assertTrue(counter.get() >= 3, "counter: " + counter.get());
    }

    /**
     * 单次休眠封顶
     */
    @Test
    public void case_maxDelay() throws Exception {
        AtomicInteger counter = new AtomicInteger();
        SimpleScheduler scheduler = build("0 0 0 1 1 ?", counter);

        setField(scheduler, "isStarted", true);
        try {
            invoke(scheduler, "run");
            assertEquals(30_000L, getField(scheduler, "delayMillis"));
        } finally {
            setField(scheduler, "isStarted", false);
        }
    }
}
