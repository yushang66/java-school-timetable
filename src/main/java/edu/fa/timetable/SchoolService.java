package edu.fa.timetable;

import edu.fa.timetable.scheduling.TimetableSolver;
import edu.fa.timetable.scheduling.TimetableSolver.Placement;
import edu.fa.timetable.scheduling.TimetableSolver.Requirement;
import edu.fa.timetable.scheduling.TimetableSolver.Room;
import edu.fa.timetable.scheduling.TimetableSolver.TeacherSlot;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class SchoolService {
    private final EntityManager db;
    private final PasswordEncoder passwords;

    SchoolService(EntityManager db, PasswordEncoder passwords) {
        this.db = db;
        this.passwords = passwords;
    }

    record Option(long id, String label) {}
    record TableRow(long id, List<String> cells) {}
    record Editor(List<TableRow> rows, Map<String, Object> values) {}
    record Lesson(long id, int day, int slot, long classId, String className, long teacherId,
                  String teacher, String subject, long roomId, String room, boolean pinned) {}
    record DayLoad(int day, long count, long percent) {}
    record Stats(long users, int lessons, long waitingMinutes, List<DayLoad> days) {}

    static class InputError extends RuntimeException {
        InputError(String key) { super(key); }
    }

    enum Section {
        classes(SchoolClass.class, SchoolClass::new),
        teachers(SchoolTeacher.class, SchoolTeacher::new),
        subjects(SchoolSubject.class, SchoolSubject::new),
        rooms(SchoolRoom.class, SchoolRoom::new),
        requirements(TeachingRequirement.class, TeachingRequirement::new),
        availability(TeacherBlock.class, TeacherBlock::new),
        lessons(ScheduledLesson.class, ScheduledLesson::new),
        users(AppAccount.class, AppAccount::new);

        final Class<? extends Row> type;
        final Supplier<? extends Row> factory;

        Section(Class<? extends Row> type, Supplier<? extends Row> factory) {
            this.type = type;
            this.factory = factory;
        }
    }

    private <T extends Row> List<T> all(Class<T> type) {
        return db.createQuery("select e from " + type.getSimpleName() + " e order by e.id", type)
            .getResultList();
    }

    private <T extends Row> T find(Class<T> type, long id) {
        T entry = db.find(type, id);
        require(entry != null, "error.missing");
        return entry;
    }

    private void lock() {
        if (db.find(TimetableLock.class, 1, LockModeType.PESSIMISTIC_WRITE) == null) {
            throw new IllegalStateException("Missing timetable lock");
        }
    }

    private static void require(boolean permitted, String message) {
        if (!permitted) {
            throw new InputError(message);
        }
    }

    private static long number(Map<String, String> form, String key, long min, long max) {
        try {
            long value = Long.parseLong(form.getOrDefault(key, ""));
            require(value >= min && value <= max, "error.value");
            return value;
        } catch (NumberFormatException ex) {
            throw new InputError("error.value");
        }
    }

    private static int day(Map<String, String> form) {
        return (int) number(form, "day", 1, TimetableSolver.DAYS);
    }

    private static int slot(Map<String, String> form) {
        return (int) number(form, "slot", 1, TimetableSolver.SLOTS_PER_DAY);
    }

    private static <T extends Row> boolean same(T left, T right) {
        return left != null && right != null && Objects.equals(left.id, right.id);
    }

    private static String label(Map<String, String> form, String key, boolean optional) {
        String value = form.getOrDefault(key, "").trim();
        require(value.length() <= 100 && (optional || !value.isBlank()), "error.value");
        return value;
    }

    private Optional<AppAccount> account(String username) {
        return db.createQuery("from AppAccount a where a.username = :username", AppAccount.class)
            .setParameter("username", username).getResultStream().findFirst();
    }

    boolean isAdministrator(String username) {
        return account(username).filter(account -> account.role == AppRole.ADMIN).isPresent();
    }

    private void verifyAdministrator(String actor) {
        if (!isAdministrator(actor)) {
            throw new AccessDeniedException("Administrator access required");
        }
    }

    UserDetails userDetails(String submittedUsername) {
        String username = submittedUsername.trim().toLowerCase(Locale.ROOT);
        AppAccount account = account(username).orElseThrow(() -> new UsernameNotFoundException(username));
        return User.withUsername(account.username).password(account.passwordHash)
            .roles(account.role.name()).build();
    }

    List<Option> classes() { return options(SchoolClass.class); }
    List<Option> teachers() { return options(SchoolTeacher.class); }
    List<Option> rooms() { return options(SchoolRoom.class); }

    private <T extends NamedItem> List<Option> options(Class<T> type) {
        return all(type).stream().map(item -> new Option(item.id, item.name))
            .sorted(Comparator.comparing(Option::label)).toList();
    }

    List<Option> subjects(String language) {
        return all(SchoolSubject.class).stream().map(s -> new Option(s.id, s.displayName(language))).toList();
    }

    List<Option> requirements(String language) {
        return all(TeachingRequirement.class).stream()
            .map(x -> new Option(x.id, x.schoolClass.name + " · " + x.subject.displayName(language) + " · " + x.teacher.name))
            .toList();
    }

    @Transactional
    public void register(String username, String password, long classId) {
        lock();
        AppAccount user = new AppAccount();
        setAccount(user, username, password, AppRole.STUDENT, find(SchoolClass.class, classId), null);
        db.persist(user);
    }

    private void setAccount(AppAccount target, String rawName, String password, AppRole role,
                            SchoolClass schoolClass, SchoolTeacher teacher) {
        String username = rawName.trim().toLowerCase(Locale.ROOT);
        require(username.matches("[a-z0-9][a-z0-9._-]{2,31}"), "error.username");
        require(account(username).filter(other -> !same(target, other)).isEmpty(), "error.duplicate");
        if (target.id == null || !password.isEmpty()) {
            require(password.length() >= 8 && password.getBytes(StandardCharsets.UTF_8).length <= 72,
                "error.password");
            target.passwordHash = passwords.encode(password);
        }
        target.username = username;
        target.role = role;
        target.schoolClass = schoolClass;
        target.teacher = teacher;
    }

    Editor editor(Section section, Long id, String language) {
        List<TableRow> rows = all(section.type).stream().map(row -> tableRow(row, language)).toList();
        Map<String, Object> values = id == null ? Map.of() : editValues(find(section.type, id));
        return new Editor(rows, values);
    }

    private TableRow tableRow(Row row, String lang) {
        List<String> cells;
        if (row instanceof SchoolClass item) {
            cells = List.of(item.name, "" + item.students);
        } else if (row instanceof SchoolRoom item) {
            cells = List.of(item.name, "" + item.capacity);
        } else if (row instanceof SchoolSubject item) {
            cells = List.of(item.name, item.displayName("en"), item.displayName("zh"));
        } else if (row instanceof NamedItem item) {
            cells = List.of(item.name);
        } else if (row instanceof TeachingRequirement item) {
            cells = List.of(item.schoolClass.name, item.subject.displayName(lang), item.teacher.name, "" + item.hours);
        } else if (row instanceof TeacherBlock item) {
            cells = List.of(item.teacher.name, "@day." + item.day, "" + item.slot);
        } else if (row instanceof ScheduledLesson item) {
            cells = List.of("@day." + item.day, "" + item.slot, item.schoolClass.name,
                item.requirement.subject.displayName(lang), item.teacher.name, item.room.name,
                item.pinned ? "@yes" : "@no");
        } else {
            AppAccount item = (AppAccount) row;
            cells = List.of(item.username, "@role." + item.role.name(),
                item.schoolClass == null ? "—" : item.schoolClass.name,
                item.teacher == null ? "—" : item.teacher.name);
        }
        return new TableRow(row.id, cells);
    }

    private Map<String, Object> editValues(Row row) {
        if (row instanceof SchoolClass item) {
            return Map.of("name", item.name, "students", item.students);
        }
        if (row instanceof SchoolRoom item) {
            return Map.of("name", item.name, "capacity", item.capacity);
        }
        if (row instanceof SchoolSubject item) {
            return Map.of("name", item.name, "nameEn", Optional.ofNullable(item.nameEn).orElse(""),
                "nameZh", Optional.ofNullable(item.nameZh).orElse(""));
        }
        if (row instanceof NamedItem item) {
            return Map.of("name", item.name);
        }
        if (row instanceof TeachingRequirement item) {
            return Map.of("classId", item.schoolClass.id, "teacherId", item.teacher.id,
                "subjectId", item.subject.id, "hours", item.hours);
        }
        if (row instanceof TeacherBlock item) {
            return Map.of("teacherId", item.teacher.id, "day", item.day, "slot", item.slot);
        }
        if (row instanceof ScheduledLesson item) {
            return Map.of("requirementId", item.requirement.id, "roomId", item.room.id,
                "day", item.day, "slot", item.slot, "pinned", item.pinned);
        }
        AppAccount item = (AppAccount) row;
        return Map.of("username", item.username, "role", item.role.name(),
            "classId", item.schoolClass == null ? 0L : item.schoolClass.id,
            "teacherId", item.teacher == null ? 0L : item.teacher.id);
    }

    @Transactional
    public void save(Section section, Long id, Map<String, String> form, String actor) {
        lock();
        verifyAdministrator(actor);
        Row row = id == null ? section.factory.get() : find(section.type, id);
        switch (section) {
            case requirements -> changeRequirement((TeachingRequirement) row, form);
            case availability -> changeBlock((TeacherBlock) row, form);
            case lessons -> changeLesson((ScheduledLesson) row, form);
            case users -> changeUser((AppAccount) row, form, actor);
            default -> changeNamedItem(section, (NamedItem) row, form);
        }
        if (id == null) {
            db.persist(row);
        }
        db.flush();
    }

    private void changeNamedItem(Section section, NamedItem item, Map<String, String> form) {
        String name = label(form, "name", false);
        require(all(section.type).stream().noneMatch(other ->
            !same(item, other) && ((NamedItem) other).name.equalsIgnoreCase(name)), "error.duplicate");
        if (item instanceof SchoolClass schoolClass) {
            int students = (int) number(form, "students", 1, 999);
            require(all(ScheduledLesson.class).stream().noneMatch(x ->
                same(schoolClass, x.schoolClass) && x.room.capacity < students), "error.capacity");
            schoolClass.students = students;
        }
        if (item instanceof SchoolRoom room) {
            int capacity = (int) number(form, "capacity", 1, 999);
            require(all(ScheduledLesson.class).stream().noneMatch(x ->
                same(room, x.room) && x.schoolClass.students > capacity), "error.capacity");
            room.capacity = capacity;
        }
        if (item instanceof SchoolSubject subject) {
            subject.nameEn = label(form, "nameEn", true);
            subject.nameZh = label(form, "nameZh", true);
        }
        item.name = name;
    }

    private void changeRequirement(TeachingRequirement item, Map<String, String> form) {
        SchoolClass schoolClass = find(SchoolClass.class, number(form, "classId", 1, Long.MAX_VALUE));
        SchoolTeacher teacher = find(SchoolTeacher.class, number(form, "teacherId", 1, Long.MAX_VALUE));
        SchoolSubject subject = find(SchoolSubject.class, number(form, "subjectId", 1, Long.MAX_VALUE));
        int hours = (int) number(form, "hours", 1, 35);
        long existing = all(ScheduledLesson.class).stream().filter(x -> same(item, x.requirement)).count();
        require(existing == 0 || (same(item.schoolClass, schoolClass) && same(item.teacher, teacher)
            && existing <= hours), "error.requirement");
        require(all(TeachingRequirement.class).stream().noneMatch(other -> !same(item, other)
            && same(schoolClass, other.schoolClass) && same(teacher, other.teacher)
            && same(subject, other.subject)), "error.duplicate");
        item.schoolClass = schoolClass;
        item.teacher = teacher;
        item.subject = subject;
        item.hours = hours;
    }

    private void changeBlock(TeacherBlock item, Map<String, String> form) {
        SchoolTeacher teacher = find(SchoolTeacher.class, number(form, "teacherId", 1, Long.MAX_VALUE));
        int day = day(form);
        int slot = slot(form);
        require(all(ScheduledLesson.class).stream().noneMatch(x ->
            same(teacher, x.teacher) && x.day == day && x.slot == slot), "error.conflict");
        require(all(TeacherBlock.class).stream().noneMatch(x ->
            !same(x, item) && same(teacher, x.teacher) && x.day == day && x.slot == slot), "error.duplicate");
        item.teacher = teacher;
        item.day = day;
        item.slot = slot;
    }

    private void changeLesson(ScheduledLesson item, Map<String, String> form) {
        TeachingRequirement req = find(TeachingRequirement.class, number(form, "requirementId", 1, Long.MAX_VALUE));
        SchoolRoom room = find(SchoolRoom.class, number(form, "roomId", 1, Long.MAX_VALUE));
        int day = day(form);
        int slot = slot(form);
        require(room.capacity >= req.schoolClass.students, "error.capacity");
        require(all(TeacherBlock.class).stream().noneMatch(x ->
            same(req.teacher, x.teacher) && x.day == day && x.slot == slot), "error.unavailable");
        List<ScheduledLesson> existing = all(ScheduledLesson.class).stream()
            .filter(other -> !same(item, other)).toList();
        require(existing.stream().noneMatch(x -> x.day == day && x.slot == slot
            && (same(room, x.room) || same(req.teacher, x.teacher) || same(req.schoolClass, x.schoolClass))),
            "error.conflict");
        require(existing.stream().filter(x -> same(req, x.requirement)).count() < req.hours, "error.hours");
        item.assign(req, room, day, slot, form.containsKey("pinned"));
    }

    private void changeUser(AppAccount item, Map<String, String> form, String actor) {
        AppRole role;
        try {
            role = AppRole.valueOf(form.getOrDefault("role", ""));
        } catch (IllegalArgumentException ex) {
            throw new InputError("error.value");
        }
        String username = form.getOrDefault("username", "");
        require(!actor.equals(item.username) || (role == AppRole.ADMIN && actor.equalsIgnoreCase(username.trim())),
            "error.currentUser");
        SchoolClass schoolClass = role == AppRole.STUDENT
            ? find(SchoolClass.class, number(form, "classId", 1, Long.MAX_VALUE)) : null;
        SchoolTeacher teacher = role == AppRole.TEACHER
            ? find(SchoolTeacher.class, number(form, "teacherId", 1, Long.MAX_VALUE)) : null;
        setAccount(item, username, form.getOrDefault("password", ""), role, schoolClass, teacher);
    }

    @Transactional
    public void delete(Section section, long id, String actor) {
        lock();
        verifyAdministrator(actor);
        Row row = find(section.type, id);
        require(!(row instanceof AppAccount account && account.username.equals(actor)), "error.currentUser");
        db.remove(row);
        db.flush();
    }

    @Transactional
    public int generate(String actor) {
        lock();
        verifyAdministrator(actor);
        List<TeachingRequirement> plans = all(TeachingRequirement.class);
        List<SchoolRoom> roomList = all(SchoolRoom.class);
        List<Requirement> requirements = plans.stream().map(x ->
            new Requirement(x.id, x.schoolClass.id, x.teacher.id, x.hours, x.schoolClass.students)).toList();
        List<Room> rooms = roomList.stream().map(x -> new Room(x.id, x.capacity)).toList();
        Set<TeacherSlot> blocks = new HashSet<>();
        all(TeacherBlock.class).forEach(x -> blocks.add(new TeacherSlot(x.teacher.id, x.day, x.slot)));
        Set<Placement> pinned = new HashSet<>();
        all(ScheduledLesson.class).stream().filter(x -> x.pinned)
            .forEach(x -> pinned.add(new Placement(x.requirement.id, x.room.id, x.day, x.slot)));
        List<Placement> result = TimetableSolver.solve(requirements, rooms, blocks, List.copyOf(pinned));
        db.createQuery("delete from ScheduledLesson x where x.pinned = false").executeUpdate();
        for (Placement placement : result) {
            if (!pinned.contains(placement)) {
                ScheduledLesson lesson = new ScheduledLesson();
                lesson.assign(find(TeachingRequirement.class, placement.requirementId()),
                    find(SchoolRoom.class, placement.roomId()), placement.day(), placement.slot(), false);
                db.persist(lesson);
            }
        }
        db.flush();
        return result.size();
    }

    List<Lesson> schedule(String username, String language, String query, int day, long classId,
                          long teacherId, String sort) {
        AppAccount account = account(username)
            .orElseThrow(() -> new AccessDeniedException("Account no longer exists"));
        String term = query.strip().toLowerCase(Locale.ROOT);
        Comparator<Lesson> order = Comparator.comparingInt(Lesson::day).thenComparingInt(Lesson::slot)
            .thenComparing(Lesson::className);
        Comparator<Lesson> comparator = switch (sort) {
            case "subject" -> Comparator.comparing(Lesson::subject, String.CASE_INSENSITIVE_ORDER).thenComparing(order);
            case "class" -> Comparator.comparing(Lesson::className, String.CASE_INSENSITIVE_ORDER).thenComparing(order);
            default -> order;
        };
        return all(ScheduledLesson.class).stream()
            .filter(x -> switch (account.role) {
                case ADMIN -> true;
                case STUDENT -> same(x.schoolClass, account.schoolClass);
                case TEACHER -> same(x.teacher, account.teacher);
            })
            .filter(x -> (day == 0 || x.day == day) && (classId == 0 || x.schoolClass.id == classId)
                && (teacherId == 0 || x.teacher.id == teacherId))
            .filter(x -> term.isBlank() || String.join(" ", x.schoolClass.name, x.teacher.name,
                x.requirement.subject.displayName(language), x.requirement.subject.name, x.room.name)
                .toLowerCase(Locale.ROOT).contains(term))
            .map(x -> new Lesson(x.id, x.day, x.slot, x.schoolClass.id, x.schoolClass.name, x.teacher.id,
                x.teacher.name, x.requirement.subject.displayName(language), x.room.id, x.room.name, x.pinned))
            .sorted(comparator).toList();
    }

    Stats stats(String actor, String language) {
        List<Lesson> lessons = schedule(actor, language, "", 0, 0, 0, "time");
        List<Long> counts = new ArrayList<>();
        List<Integer> gaps = new ArrayList<>();
        for (int day = 1; day <= TimetableSolver.DAYS; day++) {
            int selectedDay = day;
            List<Lesson> daily = lessons.stream().filter(x -> x.day == selectedDay).toList();
            counts.add((long) daily.size());
            for (long cls : daily.stream().map(Lesson::classId).distinct().toList()) {
                List<Lesson> schoolDay = daily.stream().filter(x -> x.classId == cls).toList();
                for (int i = 1; i < schoolDay.size(); i++) {
                    gaps.add(SchoolController.SLOT_MINUTES.get(schoolDay.get(i).slot - 1)
                        - SchoolController.SLOT_MINUTES.get(schoolDay.get(i - 1).slot - 1) - 45);
                }
            }
        }
        long max = counts.stream().mapToLong(Long::longValue).max().orElse(0);
        List<DayLoad> loads = new ArrayList<>();
        for (int i = 0; i < counts.size(); i++) {
            loads.add(new DayLoad(i + 1, counts.get(i), max == 0 ? 0 : counts.get(i) * 100 / max));
        }
        long users = db.createQuery("select count(a) from AppAccount a", Long.class).getSingleResult();
        long average = Math.round(gaps.stream().mapToInt(Integer::intValue).average().orElse(0));
        return new Stats(users, lessons.size(), average, loads);
    }

    @Transactional
    public void bootstrap(boolean demo, String adminUser, String adminPassword) {
        if (db.find(TimetableLock.class, 1) != null) {
            return;
        }
        TimetableLock lock = new TimetableLock();
        lock.id = 1;
        db.persist(lock);

        if (!adminPassword.isBlank()) {
            persistAccount(adminUser, adminPassword, AppRole.ADMIN, null, null);
        } else if (demo) {
            persistAccount("admin", "DemoAdmin26!", AppRole.ADMIN, null, null);
        } else {
            throw new IllegalStateException("Set ADMIN_PASSWORD before the first startup");
        }
        if (demo) {
            seedDemo();
        }
    }

    private AppAccount persistAccount(String username, String password, AppRole role, SchoolClass cls,
                                      SchoolTeacher teacher) {
        AppAccount entry = new AppAccount();
        setAccount(entry, username, password, role, cls, teacher);
        db.persist(entry);
        return entry;
    }

    private void seedDemo() {
        SchoolClass classA = new SchoolClass();
        classA.name = "7А";
        classA.students = 24;
        db.persist(classA);
        SchoolClass classB = new SchoolClass();
        classB.name = "7Б";
        classB.students = 26;
        db.persist(classB);

        List<SchoolTeacher> teachers = List.of("Анна Волкова", "Ольга Ким", "Иван Петров", "Мария Соколова")
            .stream().map(name -> {
                SchoolTeacher teacher = new SchoolTeacher();
                teacher.name = name;
                db.persist(teacher);
                return teacher;
            }).toList();
        String[][] names = {
            {"Математика", "Mathematics", "数学"}, {"Русский язык", "Russian", "俄语"},
            {"Информатика", "Computer Science", "计算机科学"}, {"История", "History", "历史"}
        };
        for (int i = 0; i < names.length; i++) {
            SchoolSubject subject = new SchoolSubject();
            subject.name = names[i][0];
            subject.nameEn = names[i][1];
            subject.nameZh = names[i][2];
            db.persist(subject);
            for (SchoolClass cls : List.of(classA, classB)) {
                TeachingRequirement req = new TeachingRequirement();
                req.schoolClass = cls;
                req.teacher = teachers.get(i);
                req.subject = subject;
                req.hours = new int[] {4, 3, 2, 2}[i];
                db.persist(req);
            }
        }
        for (int i = 0; i < 3; i++) {
            SchoolRoom room = new SchoolRoom();
            room.name = String.valueOf(101 + i);
            room.capacity = 24 + i * 4;
            db.persist(room);
        }
        TeacherBlock block = new TeacherBlock();
        block.teacher = teachers.get(0);
        block.day = 1;
        block.slot = 1;
        db.persist(block);
        persistAccount("teacher", "DemoTeacher26!", AppRole.TEACHER, null, teachers.get(0));
        persistAccount("student", "DemoStudent26!", AppRole.STUDENT, classA, null);
    }
}
