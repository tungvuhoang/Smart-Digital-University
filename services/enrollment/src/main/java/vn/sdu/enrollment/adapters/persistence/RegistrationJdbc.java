package vn.sdu.enrollment.adapters.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.Supplier;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import vn.sdu.enrollment.application.RegistrationDeadline;

/** Applies PostgreSQL timeouts from one monotonic budget on the command's JDBC thread. */
public final class RegistrationJdbc extends JdbcTemplate {
    private static final ThreadLocal<RegistrationDeadline> DEADLINE = new ThreadLocal<>();

    // An autocommit lookup uses a fresh physical connection that closes after the read.
    public RegistrationJdbc(DriverManagerDataSource dataSource) {
        super(dataSource);
    }

    public static <T> T within(RegistrationDeadline deadline, Supplier<T> databaseWork) {
        DEADLINE.set(deadline);
        try {
            deadline.requireDatabaseMillis();
            return databaseWork.get();
        } finally {
            DEADLINE.remove();
        }
    }

    static void prepareCommit(JdbcOperations jdbc) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            applyLimits(connection);
            return null;
        });
    }

    @Override
    protected void applyStatementSettings(Statement statement) throws SQLException {
        super.applyStatementSettings(statement);
        if (DEADLINE.get() != null) applyLimits(statement.getConnection());
    }

    private static void applyLimits(Connection connection) throws SQLException {
        var deadline = DEADLINE.get();
        if (deadline == null) return;
        boolean local = !connection.getAutoCommit();
        try (var limits = connection.prepareStatement("""
                SELECT set_config('lock_timeout', ?, ?), set_config('statement_timeout', ?, ?)
                """)) {
            long remaining = deadline.requireDatabaseMillis();
            limits.setString(1, Math.min(1_000, remaining) + "ms");
            limits.setBoolean(2, local);
            limits.setString(3, Math.min(3_000, remaining) + "ms");
            limits.setBoolean(4, local);
            limits.execute();
        }
        deadline.requireDatabaseMillis();
    }
}
