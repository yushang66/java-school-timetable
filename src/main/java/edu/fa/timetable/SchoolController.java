package edu.fa.timetable;

import edu.fa.timetable.SchoolService.InputError;
import edu.fa.timetable.SchoolService.Section;
import edu.fa.timetable.scheduling.TimetableSolver;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.*;
import java.util.stream.IntStream;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
class SchoolController {
    static final List<Integer> SLOT_MINUTES = List.of(480, 535, 600, 665, 725, 780, 835);
    static final List<String> SLOT_TIMES = SLOT_MINUTES.stream()
        .map(start -> time(start) + "–" + time(start + 45)).toList();
    private static final List<Integer> DAYS = IntStream.rangeClosed(1, TimetableSolver.DAYS).boxed().toList();

    private final SchoolService school;
    private final boolean demo;
    private final String authorContact;

    SchoolController(SchoolService school, @Value("${app.demo}") boolean demo,
                     @Value("${app.author.contact}") String authorContact) {
        this.school = school;
        this.demo = demo;
        this.authorContact = authorContact;
    }

    @Bean
    ApplicationRunner bootstrap(@Value("${app.bootstrap.username}") String username,
                                @Value("${app.bootstrap.password}") String password) {
        return args -> school.bootstrap(demo, username, password);
    }

    @ModelAttribute
    void global(Model model, HttpServletRequest request, Locale locale) {
        model.addAttribute("language", locale.getLanguage());
        model.addAttribute("languagePath", request.getServletPath());
        model.addAttribute("days", DAYS);
        model.addAttribute("times", SLOT_TIMES);
        model.addAttribute("demo", demo);
    }

    @GetMapping("/")
    String home() {
        return "redirect:/schedule";
    }

    @GetMapping("/login")
    String login(Principal principal) {
        return principal == null ? "login" : "redirect:/schedule";
    }

    @GetMapping("/register")
    String registerForm(Model model, Principal principal) {
        if (principal != null) {
            return "redirect:/schedule";
        }
        model.addAttribute("classes", school.classes());
        return "register";
    }

    @PostMapping("/register")
    String register(@RequestParam String username, @RequestParam String password,
                    @RequestParam long classId, Principal principal, RedirectAttributes flash) {
        if (principal != null) {
            return "redirect:/schedule";
        }
        try {
            school.register(username, password, classId);
            flash.addFlashAttribute("success", "notice.registered");
            return "redirect:/login";
        } catch (InputError error) {
            flash.addFlashAttribute("failure", error.getMessage());
            flash.addFlashAttribute("submittedUsername", username);
            return "redirect:/register";
        }
    }

    @GetMapping("/schedule")
    String timetable(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "0") int day,
                     @RequestParam(defaultValue = "0") long classId, @RequestParam(defaultValue = "0") long teacherId,
                     @RequestParam(defaultValue = "time") String sort, Principal principal, Locale locale, Model model) {
        model.addAttribute("lessons", school.schedule(principal.getName(), locale.getLanguage(), q, day, classId,
            teacherId, sort));
        model.addAttribute("classes", school.classes());
        model.addAttribute("teachers", school.teachers());
        model.addAttribute("q", q);
        model.addAttribute("selectedDay", day);
        model.addAttribute("selectedClass", classId);
        model.addAttribute("selectedTeacher", teacherId);
        model.addAttribute("sort", sort);
        return "schedule";
    }

    @GetMapping("/statistics")
    String statistics(Principal principal, Locale locale, Model model) {
        model.addAttribute("stats", school.stats(principal.getName(), locale.getLanguage()));
        return "statistics";
    }

    @GetMapping("/about")
    String about(Model model) {
        model.addAttribute("authorContact", authorContact);
        return "about";
    }

    @RequestMapping("/forbidden")
    String forbidden() {
        return "error";
    }

    @GetMapping("/admin")
    String admin() {
        return "redirect:/admin/requirements";
    }

    @GetMapping("/admin/{section}")
    String editor(@PathVariable String section, @RequestParam(required = false) Long id, Locale locale, Model model) {
        Section selected = section(section);
        String language = locale.getLanguage();
        SchoolService.Editor editor = school.editor(selected, id, language);
        Map<String, Object> values = new LinkedHashMap<>(editor.values());
        if (model.getAttribute("submitted") instanceof Map<?, ?> submitted) {
            submitted.forEach((key, value) -> values.put(key.toString(), value));
            if (!submitted.containsKey("pinned")) {
                values.put("pinned", false);
            }
        }
        model.addAttribute("section", selected.name());
        model.addAttribute("sectionNames", Arrays.stream(Section.values()).map(Enum::name).toList());
        model.addAttribute("rows", editor.rows());
        model.addAttribute("columns", columns(selected));
        model.addAttribute("fields", fields(selected, language));
        model.addAttribute("values", values);
        model.addAttribute("editId", id);
        return "admin";
    }

    @PostMapping("/admin/{section}/save")
    String save(@PathVariable String section, @RequestParam(required = false) Long id,
                @RequestParam Map<String, String> form, Principal principal, RedirectAttributes flash) {
        Section selected = section(section);
        try {
            school.save(selected, id, form, principal.getName());
            flash.addFlashAttribute("success", "notice.saved");
        } catch (InputError | DataIntegrityViolationException | ConstraintViolationException error) {
            flash.addFlashAttribute("failure", error instanceof InputError ? error.getMessage() : "error.linked");
            Map<String, String> submitted = new HashMap<>(form);
            submitted.remove("password");
            submitted.remove("_csrf");
            flash.addFlashAttribute("submitted", submitted);
            if (id != null) {
                flash.addAttribute("id", id);
            }
        }
        return "redirect:/admin/" + selected.name();
    }

    @PostMapping("/admin/{section}/delete")
    String delete(@PathVariable String section, @RequestParam long id, Principal principal, RedirectAttributes flash) {
        Section selected = section(section);
        try {
            school.delete(selected, id, principal.getName());
            flash.addFlashAttribute("success", "notice.deleted");
        } catch (InputError | DataIntegrityViolationException | ConstraintViolationException error) {
            flash.addFlashAttribute("failure", error instanceof InputError ? error.getMessage() : "error.linked");
        }
        return "redirect:/admin/" + selected.name();
    }

    @PostMapping("/admin/generate")
    String generate(Principal principal, RedirectAttributes flash) {
        try {
            flash.addFlashAttribute("generated", school.generate(principal.getName()));
            return "redirect:/schedule";
        } catch (TimetableSolver.Failure error) {
            flash.addFlashAttribute("failure", "solver." + error.reason());
            return "redirect:/admin/requirements";
        }
    }

    @ExceptionHandler(InputError.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    String inputError(InputError ex, Model model) {
        model.addAttribute("failure", ex.getMessage());
        return "error";
    }

    private static Section section(String name) {
        try {
            return Section.valueOf(name);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private static List<String> columns(Section section) {
        return switch (section) {
            case classes -> List.of("name", "students");
            case teachers -> List.of("name");
            case subjects -> List.of("nameRu", "nameEn", "nameZh");
            case rooms -> List.of("name", "capacity");
            case requirements -> List.of("classId", "subjectId", "teacherId", "hours");
            case availability -> List.of("teacherId", "day", "slot");
            case lessons -> List.of("day", "slot", "classId", "subjectId", "teacherId", "roomId", "pinned");
            case users -> List.of("username", "role", "classId", "teacherId");
        };
    }

    record Choice(String value, String label, boolean localized) {}
    record Field(String key, String caption, String type, boolean required, int min, int max, List<Choice> options) {}

    private List<Field> fields(Section section, String lang) {
        return switch (section) {
            case classes -> List.of(input("name", "text", true), numeric("students", 1, 999));
            case teachers -> List.of(input("name", "text", true));
            case rooms -> List.of(input("name", "text", true), numeric("capacity", 1, 999));
            case subjects -> List.of(new Field("name", "nameRu", "text", true, 0, 100, List.of()),
                input("nameEn", "text", false), input("nameZh", "text", false));
            case requirements -> List.of(optionField("classId", school.classes(), true),
                optionField("subjectId", school.subjects(lang), true), optionField("teacherId", school.teachers(), true),
                numeric("hours", 1, 35));
            case availability -> List.of(optionField("teacherId", school.teachers(), true), dayField(), slotField());
            case lessons -> List.of(optionField("requirementId", school.requirements(lang), true),
                optionField("roomId", school.rooms(), true), dayField(), slotField(),
                input("pinned", "checkbox", false));
            case users -> List.of(input("username", "text", true), input("password", "password", false),
                select("role", true, Arrays.stream(AppRole.values())
                    .map(x -> new Choice(x.name(), "role." + x.name(), true)).toList()),
                optionField("classId", school.classes(), false), optionField("teacherId", school.teachers(), false));
        };
    }

    private static Field input(String key, String type, boolean required) {
        return new Field(key, key, type, required, 0, key.equals("username") ? 32 : 100, List.of());
    }

    private static Field numeric(String key, int min, int max) {
        return new Field(key, key, "number", true, min, max, List.of());
    }

    private static Field select(String key, boolean required, List<Choice> choices) {
        return new Field(key, key, "select", required, 0, 0, choices);
    }

    private static Field optionField(String key, List<SchoolService.Option> options, boolean required) {
        return select(key, required, options.stream()
            .map(x -> new Choice(Long.toString(x.id()), x.label(), false)).toList());
    }

    private static Field dayField() {
        return select("day", true, DAYS.stream().map(day -> new Choice(day.toString(), "day." + day, true)).toList());
    }

    private static Field slotField() {
        return select("slot", true, IntStream.rangeClosed(1, SLOT_TIMES.size())
            .mapToObj(slot -> new Choice(Integer.toString(slot), slot + " · " + SLOT_TIMES.get(slot - 1), false)).toList());
    }

    private static String time(int minutes) {
        return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60);
    }
}
