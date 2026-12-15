package vn.sdu.enrollment.adapters.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.Supplier;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import javax.sql.DataSource;
import vn.sdu.enrollment.application.RegistrationDeadline;

/** Applies PostgreSQL timeouts from one monotonic budget on the command's JDBC thread. */
public final class RegistrationJdbc extends JdbcTemplate {
    private static final ThreadLocal<Limits> COMMAND = new ThreadLocal<>();

    private static final class Limits {
        private final RegistrationDeadline deadline;
        private Object fixedLimitsTransaction;

        private Limits(RegistrationDeadline deadline) {
            this.deadline = deadline;
        }
    }

    public RegistrationJdbc(DataSource dataSource) {
        super(dataSource);
    }

    public static <T> T within(RegistrationDeadline deadline, Supplier<T> databaseWork) {
        var previous = COMMAND.get();
        COMMAND.set(new Limits(deadline));
        try {
            deadline.requireDatabaseMillis();
            return databaseWork.get();
        } finally {
            if (previous == null) COMMAND.remove();
            else COMMAND.set(previous);
        }
    }

    static void prepareCommit(JdbcOperations jdbc) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            applyLimits(connection, null);
            return null;
        });
    }

    @Override
    protected void applyStatementSettings(Statement statement) throws SQLException {
        super.applyStatementSettings(statement);
        if (COMMAND.get() != null) {
            applyLimits(statement.getConnection(), TransactionSynchronizationManager.getResource(obtainDataSource()));
        }
    }

    private static void applyLimits(Connection connection, Object transaction) throws SQLException {
        var limits = COMMAND.get();
        if (limits == null) return;
        long remaining = limits.deadline.requireDatabaseMillis();
        // The Spring connection holder is reused within a transaction, not across retries.
        // Below the statement cap, every statement must use the remaining deadline.
        if (remaining >= 3_000 && transaction != null && transaction == limits.fixedLimitsTransaction) return;
        if (connection.getAutoCommit()) {
            throw new SQLException("Registration deadline requires transaction-local timeouts");
        }
        try (var settings = connection.prepareStatement("""
                SELECT set_config('lock_timeout', ?, ?), set_config('statement_timeout', ?, ?)
                """)) {
            remaining = limits.deadline.requireDatabaseMillis();
            settings.setString(1, Math.min(1_000, remaining) + "ms");
            settings.setBoolean(2, true);
            settings.setString(3, Math.min(3_000, remaining) + "ms");
            settings.setBoolean(4, true);
            settings.execute();
        }
        limits.fixedLimitsTransaction = remaining >= 3_000 ? transaction : null;
        limits.deadline.requireDatabaseMillis();
    }
}
