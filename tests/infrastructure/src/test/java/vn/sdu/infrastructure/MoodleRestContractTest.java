package vn.sdu.infrastructure;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MoodleRestContractTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path SDD = Path.of(System.getProperty("sdu.repository.root"), "docs/sdd/SDD-v2.0.md");

    @Test
    void documentedFormsMatchMoodle45Parameters() throws Exception {
        assertEquals(List.of("wsfunction=enrol_manual_enrol_users", "moodlewsrestformat=json",
                "enrolments[0][userid]=17", "enrolments[0][courseid]=42", "enrolments[0][roleid]=5",
                "enrolments[0][timestart]=0", "enrolments[0][timeend]=0", "enrolments[0][suspend]=0"),
                forms("22.5", "22.6").getFirst());
        var unenrol = forms("22.6", "22.7").getFirst();
        assertEquals(List.of("wsfunction=enrol_manual_unenrol_users", "moodlewsrestformat=json",
                "enrolments[0][userid]=17", "enrolments[0][courseid]=42"), unenrol);
        assertEquals("enrolments%5B0%5D%5Buserid%5D", URLEncoder.encode(
                unenrol.get(2).split("=", 2)[0], StandardCharsets.UTF_8));
        assertEquals(List.of("wsfunction=core_enrol_get_users_courses", "moodlewsrestformat=json",
                "userid=17", "returnusercount=0"), forms("22.9", "22.10").getFirst());
        assertEquals(List.of(
                List.of("wsfunction=core_user_get_users_by_field", "moodlewsrestformat=json", "field=id", "values[0]=17"),
                List.of("wsfunction=core_course_get_courses_by_field", "moodlewsrestformat=json", "field=id", "value=42")),
                forms("22.10", "22.11"));
    }

    @Test
    void documentedResponsesDistinguishMutationReadBackAndException() throws Exception {
        assertTrue(JSON.readTree(blocks("22.7", "22.8", "json").getFirst()).isNull());
        var error = JSON.readTree(blocks("22.8", "22.9", "json").getFirst());
        assertFalse(error.isNull());
        assertEquals("invalidparameter", error.required("errorcode").asString());
        assertTrue(error.required("exception").isString());
        assertTrue(error.required("message").isString());
        var courses = JSON.readTree(blocks("22.9", "22.10", "json").getFirst());
        assertTrue(courses.isArray());
        assertTrue(courses.required(0).required("id").isIntegralNumber());
        assertEquals(42, courses.required(0).required("id").asInt());
    }

    private static List<List<String>> forms(String section, String next) throws Exception {
        return blocks(section, next, "text").stream().map(form -> form.lines().toList()).toList();
    }

    private static List<String> blocks(String section, String next, String language) throws Exception {
        String document = Files.readString(SDD);
        int start = document.indexOf("## " + section + ".");
        int end = document.indexOf("## " + next + ".", start);
        return Pattern.compile("```" + language + "\\R(.*?)```", Pattern.DOTALL)
                .matcher(document.substring(start, end)).results().map(match -> match.group(1).strip()).toList();
    }
}
