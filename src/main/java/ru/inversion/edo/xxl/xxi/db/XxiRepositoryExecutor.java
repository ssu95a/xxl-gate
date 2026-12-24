package ru.inversion.edo.xxl.xxi.db;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.error.ErrorDiagnostics;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.error.XXLException;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.edo.xxl.util.log.XxlLog;
import ru.inversion.edo.xxl.xxi.availability.XxiAvailability;
import ru.inversion.edo.xxl.xxi.availability.XxiAvailabilityService;
import ru.inversion.tc.TaskContext;
import ru.inversion.utils.U;

import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
@Slf4j
public class XxiRepositoryExecutor {

   private final ObjectFactory<TaskContext> tcFactory;

   private final XxiAvailabilityService availabilityService;

   /** */
   public <T> T execute( String operation, Map<String, Object> parameters, XxiDbWork<T> work )
   {
      try( XxlLog.Scope ignored = XxlLog.module( XxlLog.Module.DB ) )
      {
         long startedAt = System.nanoTime();
         Attrs context = Attrs.create(parameters).put("operation", operation).put("phase", "verify_availability");

         log.debug( "XXI DB started: {}", ErrorDiagnostics.context(context.toMap()) );

         try {

            ensureAvailable(operation, parameters);

            context.put("phase", "open_database_session");
            try (TaskContext tc = tcFactory.getObject()) {
               context.put("phase", "execute_database_work").putIfNotNull("db_session_id", tc.getSessionID());
               T result = work.execute(tc);
               context.put("phase", "close_database_session");

               long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

               log.debug("XXI DB completed: operation={}, elapsedMs={}", operation, elapsedMs);

               return result;
            }
         }
         catch( Exception exception )
         {
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

            XXLException normalized = normalize(operation, parameters, exception);
            log.warn("XXI DB failed: elapsedMs={}, context={}, resultCode={}, message={}", elapsedMs,
                  ErrorDiagnostics.context(context.merge(normalized.getAttributes()).toMap()),
                  normalized.getResultCode(), normalized.getMessage());
            throw normalized;
         }
      }
   }


   /** */
   public void executeVoid( String operation, Map<String, Object> parameters, XxiDbVoidWork work )
   {
      execute( operation, parameters,tc -> { work.execute(tc); return null;} );
   }


   /** */
   private void ensureAvailable( String operation, Map<String, Object> parameters )
   {
      XxiAvailability availability = availabilityService.currentState();

      /* Если TECHNICAL_BREAK уже известен в БД с бизнес-запросом не идём. */
      if( availability.technicalBreak())
          throw technicalBreak( operation, parameters, availability, availability.cause() );

      /*
       * После CONNECTION_FAILURE, CHECK_FAILURE или при UNKNOWN выполняем проверку.
       * Она не должна запускать десятки одинаковых JDBC-запросов одновременно.
       */
      if( !availability.available() )
           availability = availabilityService.refreshIfUnavailable();

      if( availability.available() )
          return;

      if( availability.technicalBreak() )
          throw technicalBreak( operation, parameters, availability, null );

      throw Errors.dbError (
         "XXI is unavailable before operation: " + operation,
         availability.cause(),
         Attrs.merge( parameters, availability.parameters(), U.toMap("operation", operation) )
      );
   }


   /** */
   private XXLException normalize( String operation, Map<String, Object> parameters, Throwable failure )
   {
      /* Бизнес-ошибки и уже классифицированные payload/config  ошибки не перекрашиваем. */
      if( !availabilityService.isConnectionFailure(failure))
      {
         if( failure instanceof XXLException exception)
             return exception;

         return Errors.dbError(
           "XXI operation failed: " + operation,
           failure,
           Attrs.merge( parameters, U.toMap("operation", operation) )
         );
      }

      /* Соединение отстрелено. Проверяем marker тех. перерыва новым JDBC-вызовом. */
      XxiAvailability availability = availabilityService.refreshAfterFailure(failure);

      if( availability.technicalBreak() )
          return technicalBreak( operation, parameters, availability, failure);

      return Errors.dbError(
        "XXI connection failure: " + operation,
        failure,
        Attrs.merge( parameters, availability.parameters(), U.toMap("operation", operation) )
      );
   }

   /** */
   private XXLException technicalBreak (
      String operation,
      Map<String, Object> parameters,
      XxiAvailability availability,
      Throwable cause
   )
   {
      return Errors.technicalBreak (
        "XXI is in TECHNICAL_BREAK mode",
        cause,
        Attrs.merge( parameters, availability.parameters(), U.toMap("operation", operation) )
      );
   }

   @FunctionalInterface
   public interface XxiDbWork<T> {
      T execute(TaskContext tc) throws Exception;
   }

   @FunctionalInterface
   public interface XxiDbVoidWork {
      void execute(TaskContext tc) throws Exception;
   }
}
