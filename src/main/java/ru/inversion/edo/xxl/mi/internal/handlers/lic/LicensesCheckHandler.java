package ru.inversion.edo.xxl.mi.internal.handlers.lic;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.mi.internal.InternalRequest;
import ru.inversion.edo.xxl.mi.internal.InternalRequestHandler;
import ru.inversion.edo.xxl.mi.internal.InternalResult;
import ru.inversion.utils.Pair;
import ru.inversion.utils.S;
import ru.inversion.utils.Triplet;
import ru.inversion.utils.U;
import ru.inversion.utils.converter.TypeConverter;

import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** */
@Component
@RequiredArgsConstructor
@Slf4j
public class LicensesCheckHandler implements InternalRequestHandler {

   final private LicensesCheckRepository repo;
   final private LicensesDataHandler dataHandler;

   /** */
   @Override
   public Set<String> queryTypes() {
      return Set.of( "LICENSE_CHECK", "LICENSES_LIST" );
   }

   /** */
   private InternalResult getAvailableLicenses(InternalRequest request)
   {
      final Set<Integer> availableLicenses = repo.getAvailableLicenses( );
      log.info("MI INTERNAL LICENSES_LIST response: messageId={}, licensesList={}", request.messageId(), availableLicenses );
      return InternalResult.ok( U.toMap("licensesList", availableLicenses ) );
   }

   /** */
   private InternalResult checkLicense( InternalRequest request )
   {
      if( request.params() == null || request.params().isEmpty() || request.params().get("LICENSE_ID") == null  )
          return InternalResult.error( "BAD_REQUEST_FORMAT", "Во входящем запросе отсутствует Id нужной лицензии. Нет параметра 'LICENSE_ID' или равен NULL");

      final Integer licId = TypeConverter.convert( request.params().get("LICENSE_ID"), Integer.class );

      final Set<Integer> availableLicenses = dataHandler.availableLicenses();

      if( availableLicenses.contains(licId) )
          return InternalResult.ok( U.toMap("RESULT", true) );

      final Triplet<Boolean,String,String> t = repo.checkLic(licId);

      if( t.first ) {
         availableLicenses.add(licId);
         return InternalResult.ok( U.toMap("RESULT", true ) );
      }
      else {
         return InternalResult.ok( U.toMap("RESULT", false) );
         //return InternalResult.error(t.second, t.third, U.toMap("LICENSE_ID", licId));
      }
   }

   /** */
   @Override
   public InternalResult handle( InternalRequest request )
   {
      String queryType      = request.queryType();
      String normalizedType = queryType == null ? S.EMPTY_STRING : queryType.trim().toUpperCase(Locale.ROOT);

      return switch (normalizedType) {
         case "LICENSES_LIST" -> getAvailableLicenses(request);
         case "LICENSE_CHECK" -> checkLicense(request);
         default -> null;
      };
   }
}
