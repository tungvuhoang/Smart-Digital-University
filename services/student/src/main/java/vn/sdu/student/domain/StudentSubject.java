package vn.sdu.student.domain;

public final class StudentSubject {
    private StudentSubject() {}

    public static boolean isValid(String value) {
        return value != null && !value.isEmpty() && value.length() <= 255
                && value.chars().allMatch(character -> character <= 0x7f);
    }
}
