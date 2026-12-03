package vn.sdu.enrollment.application;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import vn.sdu.enrollment.adapters.persistence.EnrollmentReadRepository;
import vn.sdu.enrollment.adapters.persistence.EnrollmentReadRepository.RegistrationPage;
import vn.sdu.enrollment.adapters.persistence.EnrollmentReadRepository.Ownership;
import vn.sdu.enrollment.adapters.persistence.EnrollmentReadRepository.SnapshotRow;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository.LifecycleProgress;
import vn.sdu.enrollment.adapters.persistence.TermOpenRepository.Term;
import vn.sdu.enrollment.application.TermOpenService.Rejected;

@Service
public class EnrollmentReads {
    private static final Pattern CURSOR = Pattern.compile(
            "\\{\"closureId\":\"([0-9a-f-]{36})\",\"lastRegistrationId\":\"([0-9a-f-]{36})\"}");
    private final EnrollmentReadRepository repository;
    private final TermOpenRepository terms;

    public EnrollmentReads(EnrollmentReadRepository repository, TermOpenRepository terms) {
        this.repository = repository;
        this.terms = terms;
    }

    public Availability availability(UUID section) {
        var view = repository.availability(section).orElseThrow(EnrollmentReads::missing);
        if (!view.manifested() || view.capacity() == null) throw new Rejected(409, "SECTION_NOT_READY");
        return new Availability(section, view.capacity(), view.usedSeats(), view.capacity() - view.usedSeats(),
                view.registrationStatus(), view.asOf());
    }

    public RegistrationPage list(UUID student, UUID term, String status, long page, int size) {
        requireSize(size);
        if (page < 0 || page > 9_007_199_254_740_991L
                || (status != null && !List.of("ACTIVE", "CANCELLED").contains(status))) {
            throw new Rejected(400, "INVALID_REQUEST");
        }
        return repository.list(student, term, status, page, size);
    }

    public Term lifecycle(UUID term) {
        return terms.find(term).orElseThrow(EnrollmentReads::missing);
    }

    public LifecycleProgress lifecycleProgress(UUID term) {
        return terms.progress(term).orElseThrow(EnrollmentReads::missing);
    }

    public Ownership ownership(UUID registration) {
        return repository.ownership(registration).orElseThrow(EnrollmentReads::missing);
    }

    public FinalSnapshot snapshot(UUID termId, UUID closureId, String cursor, int size) {
        requireSize(size);
        var term = lifecycle(termId);
        if (!"CLOSED".equals(term.status())) throw new Rejected(409, "TERM_NOT_CLOSED");
        if (!term.closureId().equals(closureId)) throw new Rejected(409, "SNAPSHOT_CONFLICT");
        var rows = repository.snapshotRows(termId, cursor == null ? null : decode(cursor, closureId), size + 1);
        if (rows.size() <= size) {
            return new FinalSnapshot(termId, closureId, term.registrationCount(), List.copyOf(rows), null);
        }
        var items = List.copyOf(rows.subList(0, size));
        return new FinalSnapshot(termId, closureId, term.registrationCount(), items,
                encode(closureId, items.getLast().registrationId()));
    }

    public static void requireSize(int size) {
        if (size < 1 || size > 100) throw new Rejected(400, "INVALID_REQUEST");
    }

    private static Rejected missing() {
        return new Rejected(404, "RESOURCE_NOT_FOUND");
    }

    private static String encode(UUID closure, UUID registration) {
        String json = "{\"closureId\":\"" + closure + "\",\"lastRegistrationId\":\"" + registration + "\"}";
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static UUID decode(String cursor, UUID closure) {
        try {
            if (cursor.length() > 500) throw new IllegalArgumentException();
            var json = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            var fields = CURSOR.matcher(json);
            if (!fields.matches() || !closure.toString().equals(fields.group(1))) throw new IllegalArgumentException();
            UUID last = UUID.fromString(fields.group(2));
            if (!encode(closure, last).equals(cursor)) throw new IllegalArgumentException();
            return last;
        } catch (IllegalArgumentException invalid) {
            throw new Rejected(400, "INVALID_CURSOR");
        }
    }

    public record Availability(UUID sectionId, int capacity, int usedSeats, int availableSeats,
                               String registrationStatus, String asOf) {}

    public record FinalSnapshot(UUID termId, UUID closureId, int totalRegistrations, List<SnapshotRow> items,
                                String nextCursor) {}
}
