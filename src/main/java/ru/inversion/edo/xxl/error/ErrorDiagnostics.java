package ru.inversion.edo.xxl.error;

import org.postgresql.util.PSQLException;

import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

public final class ErrorDiagnostics
{
   private static final int MAX_CAUSES = 24;
   private static final Pattern ORACLE_ERROR = Pattern.compile("\\bORA-\\d{5}\\b");
   private static final Pattern ORACLE_FRAME = Pattern.compile("ORA-06512:[^\\r\\n]*?\"([^\"]+)\"[^\\r\\n]*?(\\d+)\\s*$", Pattern.MULTILINE);
   private static final Pattern REPORTED_LOCATION = Pattern.compile("(?:^|;\\s*)location=([\\w.$:#-]+)");
   private static final Pattern REPORTED_ERROR_LAYER = Pattern.compile("(?:^|;\\s*)error_layer=(XXI|XXL_ORA|XXL|MI_TRANSPORT)(?=;|$)", Pattern.MULTILINE);
   private static final Pattern REPORTED_LAYER = Pattern.compile("(?:^|;\\s*)layer=(XXI|XXL)(?=;|$)", Pattern.MULTILINE);
   private static final Pattern XXI_PACKAGE = Pattern.compile("^(?:XXI\\.)?(?:RD_PKG|AFD_PKG)(?:[.:]|$)", Pattern.CASE_INSENSITIVE);
   private static final Pattern MI_0054_PACKAGE = Pattern.compile("^(?:XXI\\.)?MI_0054_API(?:[.:]|$)", Pattern.CASE_INSENSITIVE);
   private static final List<String> FIELDS = List.of(
         "error_layer", "error_location", "entity_type", "entity_id", "namespace", "operation", "phase", "handler",
         "wsp_id", "inf_id", "inf_namespace", "request_type", "query_type", "doc_type", "file_type", "file_name",
         "req_id", "itm_id", "rsp_id", "base_id", "existing_base_id", "outfile_id", "doc_key", "task_id", "item_index",
         "incoming_inf_id", "incoming_req_id",
         "call_name", "call_uuid", "external_uuid", "original_request_uuid", "original_request_id", "request_id",
         "message_uuid", "message_id", "business_message_id", "item_external_uuid", "correlation_id", "mi_correlation_id",
         "db_session_id", "source_system", "source_module", "source_version", "response_kind", "kind", "reason_code", "status_cd",
         "ret_code", "ret_info", "res_info", "apply_result_code", "apply_result_info", "error_code", "error_info",
         "cause_code", "cause_info", "sql_state", "vendor_code", "oracle_locations",
         "payload_error_type", "payload_field", "payload_expected_type", "payload_line", "payload_column",
         "payload_size", "payload_content_type", "delivery_outcome", "retry_safe", "published"
   );

   private ErrorDiagnostics()
   {
   }

   /** Log and wire context contain metadata rather than payloads, headers or credentials. */
   public static Map<String, Object> context(Map<String, Object> source)
   {
      Map<String, Object> result = new LinkedHashMap<>();
      for (String key : FIELDS)
      {
         Object value = source.get(key);
         if (value != null)
            result.put(key, value instanceof String text ? limit(text, 2000) : value);
      }

      return result;
   }

   /** Один снимок причин и полей ошибки для лога и ответа. */
   public static Report describe(Throwable failure, Map<String, Object> attributes)
   {
      Map<String, Object> source = new LinkedHashMap<>(attributes);
      if (failure instanceof XXLException exception)
         source.putAll(exception.getAttributes());

      Map<String, Object> fields = context(source);
      Trace trace = trace(failure);
      if (failure != null)
         addOrigin(fields, failure, trace);
      return new Report(Collections.unmodifiableMap(fields), List.copyOf(trace.causes()), trace.rootCause());
   }

   private static void addOrigin(Map<String, Object> fields, Throwable failure, Trace trace)
   {
      Cause sql = databaseCause(trace.originCauses());
      if (sql != null)
      {
         fields.put("vendor_code", sql.vendorCode());
         if (sql.sqlState() != null)
            fields.put("sql_state", sql.sqlState());
         else
            fields.remove("sql_state");
      }

      List<String> oracleLocations = trace.originCauses().stream()
            .map(Cause::message).filter(Objects::nonNull)
            .flatMap(message -> ORACLE_FRAME.matcher(message).results())
            .map(frame -> frame.group(1) + ":" + frame.group(2)).distinct().toList();
      if (!oracleLocations.isEmpty())
         fields.put("oracle_locations", limit(String.join(", ", oracleLocations), 2000));

      String location = trace.originCauses().stream().map(Cause::message).map(ErrorDiagnostics::reportedLocation)
            .filter(Objects::nonNull).findFirst().orElse(null);
      if (location == null && !oracleLocations.isEmpty())
         location = oracleLocations.getFirst();
      if (location == null && fields.get("call_name") instanceof String callName)
         location = callName;
      if (location == null)
         location = trace.javaLocation();
      if (location != null)
         fields.putIfAbsent("error_location", location);

      boolean oracle = !oracleLocations.isEmpty() || sql != null && (isOracle(sql.message())
            || sql.location() != null && sql.location().startsWith("oracle.jdbc."));
      boolean xxi = failure instanceof XXLException exception && exception.getNamespace().layer() == XXLException.Layer.XXI;
      String origin = layer(failure);
      if (sql != null || oracle || xxi)
      {
         String reported = trace.originCauses().stream().map(Cause::message).map(ErrorDiagnostics::reportedLayer)
               .filter(Objects::nonNull).findFirst().orElse(null);
         if (reported != null)
            origin = reported;
         else if (sql != null && isPostgres(sql))
            origin = "POSTGRESQL";
         else if (oracle || xxi)
            origin = oracleLayer(null, fields.get("error_location") instanceof String actualLocation ? actualLocation : null);
      }
      fields.putIfAbsent("error_layer", origin);
   }

   private static Cause databaseCause(List<Cause> causes)
   {
      Cause fallback = null;
      for (Cause cause : causes)
      {
         if (cause.vendorCode() == null)
            continue;
         if (cause.vendorCode() != 0 || isPostgres(cause))
            return cause;
         if (fallback == null || fallback.sqlState() == null)
            fallback = cause;
      }
      return fallback;
   }

   private static boolean isPostgres(Cause cause)
   {
      return cause.type().startsWith("org.postgresql.");
   }

   public static String reportedLocation(String message)
   {
      if (message == null)
         return null;
      var matcher = REPORTED_LOCATION.matcher(message);
      return matcher.find() ? matcher.group(1) : null;
   }

   /** Бизнес-классификация проверяет основную цепочку, включая SQL-ошибку драйвера. */
   public static boolean hasDatabaseApplicationCode(Throwable failure, String applicationCode)
   {
      String prefix = "ORA-20002: " + applicationCode + ":";
      for (int depth = 0; failure != null && depth < MAX_CAUSES; depth++, failure = failure.getCause())
      {
         if (failure instanceof PSQLException postgres && "MI001".equals(postgres.getSQLState()))
         {
            var message = postgres.getServerErrorMessage();
            if (message != null && applicationCode.equals(message.getMessage()))
               return true;
         }
         if (failure instanceof SQLException sql && sql.getErrorCode() == 20002
               && sql.getMessage() != null && sql.getMessage().startsWith(prefix))
            return true;
      }
      return false;
   }

   public static String oracleLayer(String message, String location)
   {
      String reported = reportedLayer(message);
      if (reported != null)
         return reported;

      if (location != null && XXI_PACKAGE.matcher(location).find())
         return "XXI";
      if (location != null && MI_0054_PACKAGE.matcher(location).find())
         return "XXL_ORA";
      return "XXL";
   }

   public static String reportedLayer(String message)
   {
      if (message == null)
         return null;

      var explicit = REPORTED_ERROR_LAYER.matcher(message);
      if (explicit.find())
         return explicit.group(1);

      var matcher = REPORTED_LAYER.matcher(message);
      return matcher.find() ? matcher.group(1) : null;
   }

   private static boolean isOracle(String message)
   {
      return message != null && ORACLE_ERROR.matcher(message).find();
   }

   private static String layer(Throwable failure)
   {
      if (!(failure instanceof XXLException exception))
         return "XXL";

      return switch (exception.getNamespace().layer()) {
         case DB -> "DATABASE";
         case MI_TRANSPORT -> "MI_TRANSPORT";
         default -> "XXL";
      };
   }

   private static Trace trace(Throwable failure)
   {
      if (failure == null)
         return new Trace(List.of(), List.of(), null, null);

      var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
      var pending = new ArrayDeque<RelatedFailure>();
      var causes = new ArrayList<Cause>();
      var originCauses = new ArrayList<Cause>();
      Throwable rootCause = null;
      String javaLocation = null;
      pending.push(new RelatedFailure("reported", failure, Path.MAIN));

      while (!pending.isEmpty() && causes.size() < MAX_CAUSES)
      {
         RelatedFailure related = pending.pop();
         Throwable current = related.failure();
         if (!seen.add(current))
            continue;

         SQLException sql = current instanceof SQLException exception ? exception : null;
         StackTraceElement[] stack = current.getStackTrace();
         var cause = new Cause(related.relation(), current.getClass().getName(),
               limit(current.getMessage(), 4000), stack.length == 0 ? null : stack[0].toString(),
               sql == null ? null : sql.getSQLState(), sql == null ? null : sql.getErrorCode());
         causes.add(cause);
         if (related.path() != Path.SUPPRESSED)
            originCauses.add(cause);
         if (related.path() == Path.MAIN)
         {
            if (current != failure)
               rootCause = current;
            if (cause.location() != null)
               javaLocation = cause.location();
         }

         for (Throwable suppressed : current.getSuppressed())
            pending.push(new RelatedFailure("suppressed", suppressed, Path.SUPPRESSED));
         if (sql != null && sql.getNextException() != null)
            pending.push(new RelatedFailure("next_sql_exception", sql.getNextException(),
                  related.path() == Path.SUPPRESSED ? Path.SUPPRESSED : Path.JDBC));
         if (current.getCause() != null)
            pending.push(new RelatedFailure("cause", current.getCause(), related.path()));
      }
      // Ограничиваем размер cause_chain, сохраняя исходную причину в cause_info.
      if (!pending.isEmpty() && pending.peek().path() == Path.MAIN)
         for (Throwable deeper = pending.peek().failure(); deeper != null && seen.add(deeper); deeper = deeper.getCause())
            rootCause = deeper;

      return new Trace(causes, originCauses, rootCause, javaLocation);
   }

   public static String limit(String value, int characters)
   {
      if (value == null || value.codePointCount(0, value.length()) <= characters)
         return value;
      return value.substring(0, value.offsetByCodePoints(0, characters - 1)) + "…";
   }

   private enum Path { MAIN, JDBC, SUPPRESSED }

   private record RelatedFailure(String relation, Throwable failure, Path path) {}

   private record Trace(List<Cause> causes, List<Cause> originCauses, Throwable rootCause, String javaLocation) {}

   public record Report(Map<String, Object> fields, List<Cause> causeChain, Throwable rootCause)
   {
      public Map<String, Object> logFields()
      {
         if (causeChain.isEmpty())
            return fields;
         Map<String, Object> result = new LinkedHashMap<>(fields);
         result.put("cause_chain", causeChain);
         return result;
      }
   }

   public record Cause(String relation, String type, String message, String location, String sqlState, Integer vendorCode) {}
}
