package ru.inversion.edo.xxl.error;

import org.slf4j.Logger;

import java.util.Map;

public final class XXLExceptionLogger
{
   private XXLExceptionLogger()
   {
   }

   public static void log(
           Logger log,
           Throwable failure,
           String message,
           Map<String, Object> context
   )
   {
      if( failure instanceof XXLException exception )
      {
         log(log, exception, message, context);
         return;
      }

      log.error(
              "{}: diagnostics={}, failureClass={}, message={}",
              message,
              ErrorDiagnostics.describe(failure, context).logFields(),
              failure.getClass().getName(),
              failure.getMessage(),
              failure
      );
   }


   public static void log( Logger log, XXLException exception, String message, Map<String, Object> context )
   {
      log(log, exception, message, ErrorDiagnostics.describe(exception, context));
   }

   public static void log(Logger log, XXLException exception, String message, ErrorDiagnostics.Report report)
   {
      Map<String, Object> diagnostics = report.logFields();
      if( exception.getLogPolicy() == Errors.LogPolicy.WARN_NO_STACK )
      {
         log.warn(
                 "{}: diagnostics={}, namespace={}, resultCode={}, message={}",
                 message,
                 diagnostics,
                 exception.getNamespace(),
                 exception.getResultCode(),
                 exception.getMessage()
         );

         return;
      }

      log.error(
              "{}: diagnostics={}, namespace={}, resultCode={}, message={}",
              message,
              diagnostics,
              exception.getNamespace(),
              exception.getResultCode(),
              exception.getMessage(),
              exception
      );
   }

   /** */
   public static void log( Logger log, Throwable failure, String message )
   {
      log( log, failure, message, Map.of() );
   }
}
