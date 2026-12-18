package ru.inversion.edo.xxl.xxi.availability;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Locale;

/** Идентификаторы базы, подтверждённые в JDBC-сессии XXL. */
public record XxiDatabaseIdentity(
      String product, String name, String service, String schema, String server, Integer port,
      OffsetDateTime checkedAt)
{
   private static final String ORACLE_IDENTITY = """
         SELECT SYS_CONTEXT('USERENV', 'DB_UNIQUE_NAME'), SYS_CONTEXT('USERENV', 'SERVICE_NAME'),
                SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA'), SYS_CONTEXT('USERENV', 'SERVER_HOST')
           FROM dual
         """;
   private static final String POSTGRES_IDENTITY = """
         SELECT current_database(), current_schema(), inet_server_addr()::text, inet_server_port()
         """;

   static XxiDatabaseIdentity read(Connection connection, OffsetDateTime checkedAt) throws SQLException
   {
      String product = connection.getMetaData().getDatabaseProductName();
      String dialect = product.toLowerCase(Locale.ROOT);
      if (dialect.contains("oracle")) {
         try (var statement = connection.prepareStatement(ORACLE_IDENTITY);
              var result = statement.executeQuery()) {
            if (result.next())
               return new XxiDatabaseIdentity(product, result.getString(1), result.getString(2),
                     result.getString(3), result.getString(4), null, checkedAt);
         }
      } else if (dialect.contains("postgres")) {
         try (var statement = connection.prepareStatement(POSTGRES_IDENTITY);
              var result = statement.executeQuery()) {
            if (result.next())
               return new XxiDatabaseIdentity(product, result.getString(1), null, result.getString(2),
                     result.getString(3), result.getObject(4, Integer.class), checkedAt);
         }
      }
      return null;
   }
}
