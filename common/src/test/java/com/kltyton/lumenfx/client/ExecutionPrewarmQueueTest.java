package com.kltyton.lumenfx.client;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionPrewarmQueueTest {
    @Test
    void keepsFeaturesAndHonorsPriorityBeforeComplexityFill() {
        var niagara = new ArrayList<Object>();
        for (int i = 0; i < 170; i++) niagara.add(new Object());
        var selected = new ArrayList<>(List.of(niagara.get(5)));
        var light = new Object();
        var spark = new Object();
        ExecutionPrewarmQueue.fill(selected, List.of(spark, niagara.get(5), spark, niagara.get(165)),
                niagara, List.of(light, spark));
        assertEquals(96, selected.size());
        assertEquals(List.of(niagara.get(5), spark, niagara.get(165), niagara.get(0)), selected.subList(0, 4));
        assertEquals(96, selected.stream().distinct().count());
    }

    @Test
    void sharesTheBudgetEvenWithoutExplicitPriorities() {
        var json = new Object();
        var niagara = new ArrayList<Object>();
        for (int i = 0; i < 120; i++) niagara.add(new Object());
        var selected = new ArrayList<Object>();
        ExecutionPrewarmQueue.fill(selected, List.of(), niagara, List.of(json));
        assertEquals(96, selected.size());
        assertSame(json, selected.get(0));
        assertSame(niagara.get(94), selected.get(95));
        selected.clear();
        ExecutionPrewarmQueue.fill(selected, niagara, niagara, List.of(json));
        assertEquals(niagara.subList(0, 96), selected);
    }

    @Test
    void countsDistinctInstancesEvenWhenTheirDefinitionsAreEqual() {
        var left = new String("same");
        var right = new String("same");
        var selected = new ArrayList<String>();
        ExecutionPrewarmQueue.fill(selected, List.of(left, left), List.of(), List.of(left, right));
        assertEquals(2, selected.size());
        assertSame(left, selected.get(0));
        assertSame(right, selected.get(1));
    }

    @Test
    void isolatesOnlyFailedWaveAndReturnsToBatching() {
        var queue = new ExecutionPrewarmQueue(96, 6000);
        int warmed = 0;
        int waves = 0;
        while (queue.hasTime(50)) {
            int a = queue.start(), b = queue.end();
            if (b - a > 1) waves++;
            if (a <= 60 && b > 60 || a <= 61 && b > 61 || a <= 69 && b > 69) {
                assertEquals(b - a > 1, queue.retryIndividually());
            } else {
                warmed += b - a;
                queue.complete();
            }
        }
        assertEquals(6, waves);
        assertEquals(93, warmed);
        assertEquals(3, queue.failed());
        assertEquals(0, queue.pending());
    }

    @Test
    void budgetIncludesRetriesAndDoesNotClaimTheRest() {
        var queue = new ExecutionPrewarmQueue(19, 6000);
        queue.complete();
        assertTrue(queue.retryIndividually());
        assertFalse(queue.retryIndividually());
        assertTrue(queue.hasTime(5999));
        assertFalse(queue.hasTime(6000));
        assertEquals(1, queue.failed());
        assertEquals(2, queue.pending());
    }
}
