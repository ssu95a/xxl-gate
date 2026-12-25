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

      if (result.get("entity_id") == null)
      {
         identify(result, "DOCUMENT", "doc_key");
         identify(result, "RSD_OUTFILE", "outfile_id");
         identify(result, "MI_ITEM", "item_external_uuid");
         identify(result, "MI_RESPONSE", "rsp_id");
         identify(result, "MI_ITEM", "itm_id");
         identify(result, "MI_REQUEST", "req_id", "external_uuid", "original_request_uuid", "original_request_id");
         identify(result, "MI_MESSAGE", "request_id", "message_id", "message_uuid", "business_message_id");
         identify(result, "DOCUMENT_FILE", "file_name");
         identify(result, "TASK", "task_id");
      }
      return result;
   }

   private static void identify(Map<String, Object> fields, String type, String... ids)
   {
      if (fields.containsKey("entity_id"))
         return;

      for (String id : ids)
      {
         Object value = fields.get(id);
         if (value == null || value instanceof Number number && number.longValue() <= 0)
            continue;

         fields.put("entity_type", type);
         fields.put("entity_id", value);
         return;
      }
   }

   public static Map<String, Object> describe(Throwable failure, Map<String, Object> attributes)
   {
      Map<String, Object> source = new LinkedHashMap<>(attributes);
      if (failure instanceof XXLException exception)
         source.putAll(exception.getAttributes());

      Map<String, Object> fields = context(source);
      List<Cause> causes = causes(failure);
      List<Cause> primary = causes.stream()
            .takeWhile(cause -> "reported".equals(cause.relation()) || "cause".equals(cause.relation())).toList();
      String[] oracleLocations = primary.stream()
            .flatMap(c -> ORACLE_FRAME.matcher(c.message() == null ? "" : c.message()).results())
            .map(frame -> frame.group(1) + ":" + frame.group(2)).distinct().toArray(String[]::new);

      for (Cause cause : primary)
      {
         if (cause.vendorCode() != null)
            fields.putIfAbsent("vendor_code", cause.vendorCode());
         if (cause.sqlState() != null)
            fields.putIfAbsent("sql_state", cause.sqlState());
      }

      boolean oracle = oracleLocations.length > 0 || primary.stream().anyMatch(c -> c.vendorCode() != null
            && (isOracle(c.message()) || c.location() != null && c.location().startsWith("oracle.jdbc.")));
      boolean postgres = primary.stream().anyMatch(c -> c.type().startsWith("org.postgresql."));
      if (failure != null)
      {
         String location = primary.stream().map(Cause::message).map(ErrorDiagnostics::reportedLocation)
               .filter(java.util.Objects::nonNull).findFirst().orElse(null);
         if (location == null && oracleLocations.length > 0)
            location = oracleLocations[0];
         if (location == null && fields.get("call_name") instanceof String callName)
            location = callName;
         if (location == null)
         {
            for (Cause cause : primary)
               if (cause.location() != null) location = cause.location();
         }
         if (location != null)
            fields.putIfAbsent("error_location", location);

         String origin = postgres ? "POSTGRESQL" : layer(failure);
         if (!postgres && (oracle || failure instanceof XXLException exception
               && exception.getNamespace().layer() == XXLException.Layer.XXI))
         {
            origin = primary.stream().map(Cause::message).map(ErrorDiagnostics::reportedLayer)
                  .filter(java.util.Objects::nonNull).findFirst().orElse(oracleLayer(null, location));
         }
         fields.putIfAbsent("error_layer", origin);
      }

      if (oracleLocations.length > 0)
         fields.put("oracle_locations", limit(String.join(", ", oracleLocations), 2000));
      if (!causes.isEmpty())
         fields.put("cause_chain", causes);
      return fields;
   }

   public static String reportedLocation(String message)
   {
      if (message == null)
         return null;
      var matcher = REPORTED_LOCATION.matcher(message);
      return matcher.find() ? matcher.group(1) : null;
   }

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

   private static List<Cause> causes(Throwable failure)
   {
      if (failure == null)
         return List.of();

      var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
      var pending = new ArrayDeque<RelatedFailure>();
      var result = new ArrayList<Cause>();
      pending.push(new RelatedFailure("reported", failure));

      while (!pending.isEmpty() && result.size() < MAX_CAUSES)
      {
         RelatedFailure related = pending.pop();
         Throwable current = related.failure();
         if (!seen.add(current))
            continue;

         SQLException sql = current instanceof SQLException exception ? exception : null;
         StackTraceElement[] stack = current.getStackTrace();
         result.add(new Cause(related.relation(), current.getClass().getName(),
               limit(current.getMessage(), 4000), stack.length == 0 ? null : stack[0].toString(),
               sql == null ? null : sql.getSQLState(), sql == null ? null : sql.getErrorCode()));

         for (Throwable suppressed : current.getSuppressed())
            pending.push(new RelatedFailure("suppressed", suppressed));
         if (sql != null && sql.getNextException() != null)
            pending.push(new RelatedFailure("next_sql_exception", sql.getNextException()));
         if (current.getCause() != null)
            pending.push(new RelatedFailure("cause", current.getCause()));
      }
      return result;
   }

   public static String limit(String value, int characters)
   {
      if (value == null || value.codePointCount(0, value.length()) <= characters)
         return value;
      return value.substring(0, value.offsetByCodePoints(0, characters - 1)) + "…";
   }

   private record RelatedFailure(String relation, Throwable failure) {}

   public record Cause(String relation, String type, String message, String location, String sqlState, Integer vendorCode) {}
}
