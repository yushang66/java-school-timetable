package edu.fa.timetable.scheduling;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TimetableSolver {
    public static final int DAYS = 5;
    public static final int SLOTS_PER_DAY = 7;

    private static final int WEEK_SLOTS = DAYS * SLOTS_PER_DAY;
    private static final long WEEK_MASK = (1L << WEEK_SLOTS) - 1;
    private static final int SEARCH_LIMIT = 50_000;

    private TimetableSolver() {
    }

    public record Requirement(long id, long classId, long teacherId, int hours, int students) {
    }

    public record Room(long id, int capacity) {
    }

    public record TeacherSlot(long teacherId, int day, int slot) {
    }

    public record Placement(long requirementId, long roomId, int day, int slot) {
    }

    public static final class Failure extends RuntimeException {
        private final String reason;

        private Failure(String reason, String details) {
            super(details);
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }

    /** Returns a complete schedule including its supplied fixed lessons. */
    public static List<Placement> solve(List<Requirement> requirements, List<Room> rooms,
                                        Set<TeacherSlot> unavailable, List<Placement> pinned) {
        if (requirements == null || rooms == null || unavailable == null || pinned == null) {
            throw invalid("All scheduling input collections are required.");
        }
        if (requirements.isEmpty() || rooms.isEmpty()) {
            throw new Failure("empty", "A timetable needs teaching requirements and rooms.");
        }
        return new Search(requirements, rooms, unavailable, pinned).solve();
    }

    private static final class Search {
        private final Map<Long, Demand> demands = new LinkedHashMap<>();
        private final Map<Long, RoomCalendar> rooms = new HashMap<>();
        private final List<Placement> placements = new ArrayList<>();
        private int remaining;

        private Search(List<Requirement> requirements, List<Room> roomList,
                       Set<TeacherSlot> unavailable, List<Placement> pinned) {
            for (Room room : roomList) {
                if (room == null || room.id() < 1 || room.capacity() < 1
                        || rooms.putIfAbsent(room.id(), new RoomCalendar(room)) != null) {
                    throw invalid("Room IDs must be distinct and capacity must be positive.");
                }
            }
            List<RoomCalendar> orderedRooms = rooms.values().stream()
                    .sorted(Comparator.comparingInt((RoomCalendar entry) -> entry.room.capacity())
                            .thenComparingLong(entry -> entry.room.id()))
                    .toList();

            Map<Long, Long> blocked = new HashMap<>();
            for (TeacherSlot slot : unavailable) {
                if (slot == null || slot.teacherId() < 1) {
                    throw invalid("Teacher availability requires a valid teacher ID.");
                }
                long time = 1L << slotIndex(slot.day(), slot.slot());
                blocked.merge(slot.teacherId(), time, (previous, additional) -> previous | additional);
            }

            for (Requirement requirement : requirements) {
                if (requirement == null || requirement.id() < 1 || requirement.classId() < 1
                        || requirement.teacherId() < 1 || requirement.hours() < 1
                        || requirement.hours() > WEEK_SLOTS || requirement.students() < 1) {
                    throw invalid("Teaching requirements need valid IDs, hours, and class size.");
                }
            }
            Map<Long, Calendar> classes = new HashMap<>();
            Map<Long, Calendar> teachers = new HashMap<>();
            for (Requirement requirement : requirements.stream().sorted(Comparator.comparingLong(Requirement::id)).toList()) {
                Calendar schoolClass = classes.computeIfAbsent(requirement.classId(), id -> new Calendar(0));
                Calendar teacher = teachers.computeIfAbsent(requirement.teacherId(), id -> new Calendar(blocked.getOrDefault(id, 0L)));
                List<RoomCalendar> compatible = orderedRooms.stream()
                        .filter(room -> room.room.capacity() >= requirement.students())
                        .toList();
                Demand demand = new Demand(requirement, schoolClass, teacher, compatible);
                if (demands.putIfAbsent(requirement.id(), demand) != null) {
                    throw invalid("Teaching requirement IDs must be distinct.");
                }
                schoolClass.required += requirement.hours();
                teacher.required += requirement.hours();
                remaining += requirement.hours();
            }

            for (Placement placement : pinned) {
                if (placement == null) {
                    throw invalid("A fixed lesson is missing.");
                }
                Demand demand = demands.get(placement.requirementId());
                RoomCalendar room = rooms.get(placement.roomId());
                int index = slotIndex(placement.day(), placement.slot());
                long time = 1L << index;
                if (demand == null || room == null || demand.remaining == 0
                        || room.room.capacity() < demand.requirement.students()
                        || ((demand.schoolClass.occupied | demand.teacher.occupied | room.occupied) & time) != 0) {
                    throw invalid("A fixed lesson conflicts with the scheduling input.");
                }
                place(demand, new Candidate(room, index));
            }

            if (classes.values().stream().anyMatch(Calendar::overCapacity)
                    || teachers.values().stream().anyMatch(Calendar::overCapacity)
                    || ((long) roomList.size() * WEEK_SLOTS < remaining + placements.size())) {
                throw infeasible();
            }
        }

        private List<Placement> solve() {
            Deque<Branch> branches = new ArrayDeque<>();
            int states = 0;
            while (remaining > 0) {
                if (++states > SEARCH_LIMIT) {
                    throw new Failure("limit", "The scheduler reached its search limit.");
                }
                Branch next = chooseBranch();
                if (next != null) {
                    branches.push(next);
                }

                // If a branch is exhausted, undo its parent's active choice before trying siblings.
                while (!branches.isEmpty()) {
                    Branch branch = branches.peek();
                    if (branch.index > 0) {
                        unplace(branch.demand, branch.candidates.get(branch.index - 1));
                    }
                    if (branch.index < branch.candidates.size()) {
                        place(branch.demand, branch.candidates.get(branch.index++));
                        break;
                    }
                    branches.pop();
                }
                if (branches.isEmpty()) {
                    throw infeasible();
                }
            }
            placements.sort(Comparator.comparingInt(Placement::day).thenComparingInt(Placement::slot)
                    .thenComparingLong(Placement::requirementId).thenComparingLong(Placement::roomId));
            return List.copyOf(placements);
        }

        private Branch chooseBranch() {
            Demand chosen = null;
            int bestSlack = Integer.MAX_VALUE;
            int bestAlternatives = Integer.MAX_VALUE;
            for (Demand demand : demands.values()) {
                if (demand.remaining == 0) {
                    continue;
                }
                long free = demand.free();
                long distinctTimes = 0L;
                int alternatives = 0;
                for (RoomCalendar room : demand.rooms) {
                    long timesInRoom = free & ~room.occupied;
                    distinctTimes |= timesInRoom;
                    alternatives += Long.bitCount(timesInRoom);
                }
                // Several rooms at the same time still provide only one lesson for this class.
                int slack = Long.bitCount(distinctTimes) - demand.remaining;
                if (slack < 0) {
                    return null;
                }
                if (slack < bestSlack || (slack == bestSlack && alternatives < bestAlternatives)) {
                    chosen = demand;
                    bestSlack = slack;
                    bestAlternatives = alternatives;
                }
            }
            return new Branch(chosen, candidatesFor(chosen));
        }

        private List<Candidate> candidatesFor(Demand demand) {
            List<Candidate> candidates = new ArrayList<>();
            long free = demand.free();
            for (RoomCalendar room : demand.rooms) {
                long times = free & ~room.occupied;
                while (times != 0L) {
                    int index = Long.numberOfTrailingZeros(times);
                    candidates.add(new Candidate(room, index));
                    times &= times - 1;
                }
            }
            // Spread repeated lessons and class load across the week when the constraints allow it.
            candidates.sort(Comparator.comparingInt((Candidate item) -> demand.daily[item.day() - 1])
                    .thenComparingInt(item -> demand.schoolClass.daily[item.day() - 1])
                    .thenComparingInt(Candidate::slot)
                    .thenComparingInt(Candidate::day)
                    .thenComparingInt(item -> item.room.room.capacity())
                    .thenComparingLong(item -> item.room.room.id()));
            return candidates;
        }

        private void place(Demand demand, Candidate candidate) {
            long time = 1L << candidate.index;
            --remaining;
            --demand.remaining;
            int day = candidate.day();
            ++demand.daily[day - 1];
            ++demand.schoolClass.daily[day - 1];
            demand.schoolClass.occupied |= time;
            demand.teacher.occupied |= time;
            candidate.room.occupied |= time;
            placements.add(new Placement(demand.requirement.id(), candidate.room.room.id(), day, candidate.slot()));
        }

        private void unplace(Demand demand, Candidate candidate) {
            long time = 1L << candidate.index;
            ++remaining;
            ++demand.remaining;
            int day = candidate.day();
            --demand.daily[day - 1];
            --demand.schoolClass.daily[day - 1];
            demand.schoolClass.occupied &= ~time;
            demand.teacher.occupied &= ~time;
            candidate.room.occupied &= ~time;
            placements.remove(placements.size() - 1);
        }
    }

    private static final class Demand {
        private final Requirement requirement;
        private final Calendar schoolClass;
        private final Calendar teacher;
        private final List<RoomCalendar> rooms;
        private final int[] daily = new int[DAYS];
        private int remaining;

        private Demand(Requirement requirement, Calendar schoolClass, Calendar teacher, List<RoomCalendar> rooms) {
            this.requirement = requirement;
            this.schoolClass = schoolClass;
            this.teacher = teacher;
            this.rooms = rooms;
            remaining = requirement.hours();
        }

        private long free() {
            return WEEK_MASK & ~(schoolClass.occupied | teacher.occupied);
        }
    }

    private static final class Calendar {
        private final long unavailable;
        private final int[] daily = new int[DAYS];
        private long occupied;
        private int required;

        private Calendar(long unavailable) {
            this.unavailable = unavailable;
            occupied = unavailable;
        }

        private boolean overCapacity() {
            return required > WEEK_SLOTS - Long.bitCount(unavailable);
        }
    }

    private static final class RoomCalendar {
        private final Room room;
        private long occupied;

        private RoomCalendar(Room room) {
            this.room = room;
        }
    }

    private record Candidate(RoomCalendar room, int index) {
        private int day() {
            return index / SLOTS_PER_DAY + 1;
        }

        private int slot() {
            return index % SLOTS_PER_DAY + 1;
        }
    }

    private static final class Branch {
        private final Demand demand;
        private final List<Candidate> candidates;
        private int index;

        private Branch(Demand demand, List<Candidate> candidates) {
            this.demand = demand;
            this.candidates = candidates;
        }
    }

    private static int slotIndex(int day, int slot) {
        if (day < 1 || day > DAYS || slot < 1 || slot > SLOTS_PER_DAY) {
            throw invalid("A lesson must be in the school week and within its daily periods.");
        }
        return (day - 1) * SLOTS_PER_DAY + slot - 1;
    }

    private static Failure invalid(String details) {
        return new Failure("invalid", details);
    }

    private static Failure infeasible() {
        return new Failure("infeasible", "No complete timetable satisfies the supplied constraints.");
    }
}
