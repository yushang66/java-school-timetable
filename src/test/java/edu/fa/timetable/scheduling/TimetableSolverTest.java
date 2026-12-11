package edu.fa.timetable.scheduling;

import edu.fa.timetable.scheduling.TimetableSolver.Failure;
import edu.fa.timetable.scheduling.TimetableSolver.Placement;
import edu.fa.timetable.scheduling.TimetableSolver.Requirement;
import edu.fa.timetable.scheduling.TimetableSolver.Room;
import edu.fa.timetable.scheduling.TimetableSolver.TeacherSlot;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static edu.fa.timetable.scheduling.TimetableSolver.DAYS;
import static edu.fa.timetable.scheduling.TimetableSolver.SLOTS_PER_DAY;
import static edu.fa.timetable.scheduling.TimetableSolver.solve;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimetableSolverTest {
    @Test
    void fulfillsTeachingHoursAndPreservesFixedLessonsWithoutResourceConflicts() {
        List<Requirement> requirements = List.of(new Requirement(1, 11, 21, 4, 36),
                new Requirement(2, 12, 21, 3, 20), new Requirement(3, 11, 22, 2, 36));
        List<Room> rooms = List.of(new Room(31, 40), new Room(32, 24));
        Set<TeacherSlot> unavailable = Set.of(new TeacherSlot(21, 2, 1), new TeacherSlot(22, 3, 1));
        Placement pinned = new Placement(1, 31, 3, 2);

        List<Placement> timetable = solve(requirements, rooms, unavailable, List.of(pinned));

        assertTrue(timetable.contains(pinned));
        assertEquals(9, timetable.size());
        Map<Long, Integer> hours = new HashMap<>();
        Set<ResourceSlot> classes = new HashSet<>();
        Set<ResourceSlot> teachers = new HashSet<>();
        Set<ResourceSlot> classrooms = new HashSet<>();
        for (Placement placement : timetable) {
            Requirement requirement = requirements.get((int) placement.requirementId() - 1);
            hours.merge(requirement.id(), 1, Integer::sum);
            assertTrue(classes.add(new ResourceSlot(requirement.classId(), placement.day(), placement.slot())));
            assertTrue(teachers.add(new ResourceSlot(requirement.teacherId(), placement.day(), placement.slot())));
            assertTrue(classrooms.add(new ResourceSlot(placement.roomId(), placement.day(), placement.slot())));
            assertFalse(unavailable.contains(new TeacherSlot(requirement.teacherId(), placement.day(), placement.slot())));
            Room room = rooms.stream().filter(item -> item.id() == placement.roomId()).findFirst().orElseThrow();
            assertTrue(room.capacity() >= requirement.students());
        }
        assertEquals(Map.of(1L, 4, 2L, 3, 3L, 2), hours);
    }

    @Test
    void backtracksWhenTheFirstChoiceConsumesTheOnlySharedPeriod() {
        List<Requirement> requirements = List.of(new Requirement(1, 11, 21, 1, 20),
                new Requirement(2, 12, 22, 1, 20), new Requirement(3, 13, 23, 1, 20));
        Set<TeacherSlot> unavailable = new HashSet<>(unavailableExceptPeriodsOnMonday(21, Set.of(1, 2)));
        unavailable.addAll(unavailableExceptPeriodsOnMonday(22, Set.of(1, 3)));
        unavailable.addAll(unavailableExceptPeriodsOnMonday(23, Set.of(1, 3)));

        List<Placement> timetable = solve(requirements, List.of(new Room(31, 24)), unavailable, List.of());

        assertEquals(List.of(new Placement(2, 31, 1, 1), new Placement(1, 31, 1, 2),
                new Placement(3, 31, 1, 3)), timetable);
    }

    @Test
    void doesNotCountParallelRoomsAsSeparatePeriodsForOneClass() {
        List<Requirement> requirements = List.of(new Requirement(1, 11, 21, 2, 20),
                new Requirement(2, 11, 22, 1, 20));
        List<Room> rooms = List.of(new Room(31, 24), new Room(32, 24), new Room(33, 24));
        Set<TeacherSlot> unavailable = unavailableExceptPeriodsOnMonday(21, Set.of(1, 2));
        List<Placement> pinned = List.of(new Placement(2, 31, 1, 1));

        Failure problem = assertThrows(Failure.class, () -> solve(requirements, rooms, unavailable, pinned));

        assertEquals("infeasible", problem.reason());
    }

    @Test
    void rejectsConflictingFixedLessonsBeforeSearch() {
        List<Requirement> requirements = List.of(new Requirement(1, 11, 21, 1, 20),
                new Requirement(2, 12, 21, 1, 20));
        List<Room> rooms = List.of(new Room(31, 24), new Room(32, 24));
        List<Placement> pinned = List.of(new Placement(1, 31, 1, 1), new Placement(2, 32, 1, 1));

        Failure problem = assertThrows(Failure.class, () -> solve(requirements, rooms, Set.of(), pinned));

        assertEquals("invalid", problem.reason());
    }

    @Test
    void reportsAnInfeasibleScheduleWhenNoRoomIsLargeEnough() {
        List<Requirement> requirements = List.of(new Requirement(1, 11, 21, 2, 25));
        List<Room> rooms = List.of(new Room(31, 24));

        Failure problem = assertThrows(Failure.class, () -> solve(requirements, rooms, Set.of(), List.of()));

        assertEquals("infeasible", problem.reason());
    }

    @Test
    void favorsEvenDistributionAndProducesDeterministicOrder() {
        Requirement mathematics = new Requirement(1, 11, 21, 5, 25);
        Requirement literature = new Requirement(2, 11, 22, 3, 25);
        Room classroom = new Room(31, 26);
        Room hall = new Room(32, 60);

        List<Placement> timetable = solve(List.of(mathematics, literature), List.of(classroom, hall), Set.of(), List.of());
        List<Placement> reordered = solve(List.of(literature, mathematics), List.of(hall, classroom), Set.of(), List.of());

        assertEquals(timetable, reordered);
        assertEquals(5L, timetable.stream().filter(item -> item.requirementId() == 1)
                .map(Placement::day).distinct().count());
        assertEquals(3L, timetable.stream().filter(item -> item.requirementId() == 2)
                .map(Placement::day).distinct().count());
    }

    @Test
    void distinguishesMissingInputFromMalformedPeriods() {
        List<Requirement> requirements = List.of(new Requirement(1, 11, 21, 1, 20));
        List<Room> rooms = List.of(new Room(31, 24));

        Failure missing = assertThrows(Failure.class, () -> solve(List.of(), rooms, Set.of(), List.of()));
        Failure malformed = assertThrows(Failure.class,
                () -> solve(requirements, rooms, Set.of(new TeacherSlot(21, 6, 1)), List.of()));

        assertEquals("empty", missing.reason());
        assertEquals("invalid", malformed.reason());
    }

    private static Set<TeacherSlot> unavailableExceptPeriodsOnMonday(long teacher, Set<Integer> periods) {
        Set<TeacherSlot> unavailable = new HashSet<>();
        for (int day = 1; day <= DAYS; day++) {
            for (int period = 1; period <= SLOTS_PER_DAY; period++) {
                if (day != 1 || !periods.contains(period)) {
                    unavailable.add(new TeacherSlot(teacher, day, period));
                }
            }
        }
        return unavailable;
    }

    private record ResourceSlot(long resourceId, int day, int period) {
    }
}
