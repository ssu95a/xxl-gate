package ru.inversion.edo.xxl.mi.internal.handlers.lic;

import org.springframework.stereotype.Repository;
import ru.inversion.datacall.IDataCall;
import ru.inversion.datacall.SQLCallBuilder;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;
import ru.inversion.utils.Pair;
import ru.inversion.utils.Triplet;

import java.net.URL;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@Repository
public class LicensesCheckRepository {

   private static final URL DEF_XML = LicensesCheckRepository.class.getResource("plsql/def.xml");

   private static final String AVAILABLE_LICENSES_SQL_ORA =
         "SELECT lic_Id FROM mi_lic WHERE QTRN.Get_Bank_Name(issc => lic_Id) IS NOT NULL";

   private static final String AVAILABLE_LICENSES_SQL_PG =
           "SELECT lic_Id FROM mi_lic WHERE QTRN.Get_Bank_Name(issc => lic_Id::int4) IS NOT NULL";

   private final XxiRepositoryExecutor db;

   public LicensesCheckRepository( XxiRepositoryExecutor db ) {
      this.db = db;
   }

   private static List<Integer> readAvailableLicenses(TaskContext tc) throws SQLException
   {
      List<Integer> licenses = new ArrayList<>();

      try (
         PreparedStatement statement = tc.getConnection().prepareStatement( tc.isOracle() ? AVAILABLE_LICENSES_SQL_ORA : AVAILABLE_LICENSES_SQL_PG );
         ResultSet rows = statement.executeQuery()
      )
      {
            while (rows.next())
            {
               int licenseId = rows.getInt(1);
               if (!rows.wasNull())
                   licenses.add(licenseId);
            }
      }
      return licenses;
   }


   static final String PROCESS_LICENSES_CHECKED = "MI_License_Api.check_Lic";

   /** */
   private static Triplet<Boolean,String,String> checkLic(TaskContext tc, int licId )
   {
      try( IDataCall call = SQLCallBuilder.NEW(tc).name(PROCESS_LICENSES_CHECKED).url(DEF_XML).build( ) )
      {
           call.set("lic_id", licId).execute();

           Integer ret = call.<Integer>getReturnValue();

           if( ret == null )
               throw Errors.xxiCallFailed( PROCESS_LICENSES_CHECKED, 0L, -1, "out parameter '_return' is null", null );

           if( ret == 1 )
               return Triplet.makeTriplet( true, "SUCCESS", null );

           return Triplet.makeTriplet( false, "NO_LICENSE", call.get("result_info") );
      }
      catch( Exception e ) {
         return Triplet.makeTriplet( false, "ERROR_ON_CHECK_LICENSE", e.getLocalizedMessage() );
      }
   }


   /** */
   public Set<Integer> getAvailableLicenses()
   {
      List<Integer> licenses = db.execute("getAvailableLicenses", Map.of(), LicensesCheckRepository::readAvailableLicenses );
      return new TreeSet<>(licenses);
   }


   /** */
   public Triplet<Boolean,String,String> checkLic( int licId )
   {
      return db.execute( "checkLic", Map.of(), tc->checkLic(tc, licId) );
   }
}
