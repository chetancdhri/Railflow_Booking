package com.railflow.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.railflow.booking.client.JourneyInfo.CoachInfo;
import com.railflow.common.web.ApiException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SeatAllocatorTest {

    private final List<CoachInfo> coaches = List.of(new CoachInfo("B1", "AC3", 8), new CoachInfo("B2", "AC3", 8));

    @Test
    void allocatesContiguousBlockInSingleCoach() {
        List<String> seats = SeatAllocator.allocate(coaches, Set.of("B1-2"), 3, null);
        assertThat(seats).containsExactly("B1-3", "B1-4", "B1-5");
    }

    @Test
    void prefersBestFitCoachToReduceFragmentation() {
        // B1 has 3 free (6,7,8), B2 has 8 free -> a group of 3 should go to B1
        Set<String> taken = Set.of("B1-1", "B1-2", "B1-3", "B1-4", "B1-5");
        assertThat(SeatAllocator.allocate(coaches, taken, 3, null)).containsExactly("B1-6", "B1-7", "B1-8");
    }

    @Test
    void spreadsAcrossCoachesWhenNoContiguousBlock() {
        Set<String> taken = Set.of("B1-2", "B1-4", "B1-6", "B1-8", "B2-2", "B2-4", "B2-6", "B2-8");
        List<String> seats = SeatAllocator.allocate(coaches, taken, 3, null);
        assertThat(seats).hasSize(3).doesNotContainAnyElementsOf(taken);
    }

    @Test
    void failsWhenNotEnoughSeats() {
        Set<String> taken = new java.util.HashSet<>();
        for (int i = 1; i <= 8; i++) {
            taken.add("B1-" + i);
            if (i > 1) {
                taken.add("B2-" + i);
            }
        }
        assertThatThrownBy(() -> SeatAllocator.allocate(coaches, taken, 2, null))
                .isInstanceOf(ApiException.class).hasMessageContaining("Only 1 seat");
    }

    @Test
    void honoursExplicitSelection() {
        assertThat(SeatAllocator.allocate(coaches, Set.of(), 2, List.of("b2-5", "B2-6"))).containsExactly("B2-5", "B2-6");
    }

    @Test
    void rejectsExplicitSeatThatIsTakenOrInvalid() {
        assertThatThrownBy(() -> SeatAllocator.allocate(coaches, Set.of("B1-1"), 1, List.of("B1-1")))
                .hasMessageContaining("no longer available");
        assertThatThrownBy(() -> SeatAllocator.allocate(coaches, Set.of(), 1, List.of("Z9-1")))
                .hasMessageContaining("does not exist");
        assertThatThrownBy(() -> SeatAllocator.allocate(coaches, Set.of(), 2, List.of("B1-1", "B1-1")))
                .hasMessageContaining("distinct");
    }

    @Test
    void randomisedAllocationStillReturnsContiguousFreeBlock() {
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < 100; i++) {
            List<String> seats = SeatAllocator.allocate(coaches, Set.of("B1-4"), 3, null, rnd);
            String coach = seats.get(0).split("-")[0];
            int first = Integer.parseInt(seats.get(0).split("-")[1]);
            assertThat(seats).doesNotContain("B1-4")
                    .containsExactly(coach + "-" + first, coach + "-" + (first + 1), coach + "-" + (first + 2));
        }
    }
}
