package edu.fa.timetable;

import jakarta.persistence.*;

@MappedSuperclass
abstract class Row {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
}

@MappedSuperclass
abstract class NamedItem extends Row {
    @Column(nullable = false, unique = true, length = 100)
    String name;
}

@Entity @Table(name = "school_class")
class SchoolClass extends NamedItem {
    @Column(nullable = false)
    int students;
}

@Entity @Table(name = "school_teacher")
class SchoolTeacher extends NamedItem {}

@Entity @Table(name = "school_subject")
class SchoolSubject extends NamedItem {
    @Column(length = 100)
    String nameEn;
    @Column(length = 100)
    String nameZh;

    String displayName(String language) {
        String translated = switch (language) {
            case "en" -> nameEn;
            case "zh" -> nameZh;
            default -> name;
        };
        return translated == null || translated.isBlank() ? name : translated;
    }
}

@Entity @Table(name = "school_room")
class SchoolRoom extends NamedItem {
    @Column(nullable = false)
    int capacity;
}

@Entity
@Table(name = "teaching_requirement", uniqueConstraints = @UniqueConstraint(
    columnNames = {"class_id", "teacher_id", "subject_id"}))
class TeachingRequirement extends Row {
    @ManyToOne(optional = false)
    @JoinColumn(name = "class_id", nullable = false)
    SchoolClass schoolClass;
    @ManyToOne(optional = false)
    @JoinColumn(name = "teacher_id", nullable = false)
    SchoolTeacher teacher;
    @ManyToOne(optional = false)
    @JoinColumn(name = "subject_id", nullable = false)
    SchoolSubject subject;
    @Column(nullable = false)
    int hours;
}

@Entity
@Table(name = "teacher_block", uniqueConstraints = @UniqueConstraint(
    columnNames = {"teacher_id", "week_day", "period_index"}))
class TeacherBlock extends Row {
    @ManyToOne(optional = false)
    @JoinColumn(name = "teacher_id", nullable = false)
    SchoolTeacher teacher;
    @Column(name = "week_day", nullable = false)
    int day;
    @Column(name = "period_index", nullable = false)
    int slot;
}

@Entity
@Table(name = "scheduled_lesson", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"room_id", "week_day", "period_index"}),
    @UniqueConstraint(columnNames = {"class_id", "week_day", "period_index"}),
    @UniqueConstraint(columnNames = {"teacher_id", "week_day", "period_index"})
})
class ScheduledLesson extends Row {
    @ManyToOne(optional = false)
    @JoinColumn(name = "requirement_id", nullable = false)
    TeachingRequirement requirement;
    @ManyToOne(optional = false)
    @JoinColumn(name = "room_id", nullable = false)
    SchoolRoom room;
    @ManyToOne(optional = false)
    @JoinColumn(name = "class_id", nullable = false)
    SchoolClass schoolClass;
    @ManyToOne(optional = false)
    @JoinColumn(name = "teacher_id", nullable = false)
    SchoolTeacher teacher;
    @Column(name = "week_day", nullable = false)
    int day;
    @Column(name = "period_index", nullable = false)
    int slot;
    @Column(nullable = false)
    boolean pinned;

    void assign(TeachingRequirement requirement, SchoolRoom room, int day, int slot, boolean pinned) {
        this.requirement = requirement;
        this.room = room;
        this.schoolClass = requirement.schoolClass;
        this.teacher = requirement.teacher;
        this.day = day;
        this.slot = slot;
        this.pinned = pinned;
    }
}

enum AppRole { ADMIN, TEACHER, STUDENT }

@Entity @Table(name = "app_account")
class AppAccount extends Row {
    @Column(nullable = false, unique = true, length = 32)
    String username;
    @Column(nullable = false, length = 100)
    String passwordHash;
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    AppRole role;
    @ManyToOne
    SchoolClass schoolClass;
    @ManyToOne
    SchoolTeacher teacher;
}

@Entity @Table(name = "timetable_lock")
class TimetableLock {
    @Id
    Integer id;
}
