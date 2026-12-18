package ru.inversion.edo.xxl.mi.internal.handlers.lic;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.mi.internal.InternalRequest;
import ru.inversion.edo.xxl.mi.internal.InternalRequestHandler;
import ru.inversion.edo.xxl.mi.internal.InternalResult;
import ru.inversion.utils.U;

import java.util.Locale;
import java.util.Set;

/** */
@Component
@RequiredArgsConstructor
public class LicensesCheckHandler implements InternalRequestHandler {

   final private LicensesCheckRepository repo;

   /** */
   @Override
   public Set<String> queryTypes() {
      return Set.of( "LICENSE_CHECK", "LICENSES_LIST" );
   }

   /** */
   private InternalResult getAvailableLicenses( )
   {
      final Set<Integer> availableLicenses = repo.getAvailableLicenses( );
      return InternalResult.ok( U.toMap("licensesList", availableLicenses ) );
   }

   /** */
   private InternalResult checkLicense( InternalRequest request )
   {
      return InternalResult.error( "QUERY_NOT_IMPL", "Query 'LICENSE_CHECK' is not impl yet");
   }

   /** */
   @Override
   public InternalResult handle( InternalRequest request ) {
      String queryType = request.queryType();
      String normalizedType = queryType == null ? "" : queryType.trim().toUpperCase(Locale.ROOT);
      return switch (normalizedType) {
         case "LICENSES_LIST" -> getAvailableLicenses();
         case "LICENSE_CHECK" -> checkLicense(request);
         default -> null;
      };
   }
}
