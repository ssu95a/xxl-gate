package ru.inversion.edo.xxl.mi.internal.handlers.lic;

import org.springframework.stereotype.Repository;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;
import ru.inversion.utils.U;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

@Repository
public class LicensesCheckRepository {

   private static final String AVAILABLE_LICENSES_SQL =
         "SELECT lic_Id FROM mi_lic WHERE QTRN.Get_Bank_Name(issc => lic_Id) IS NOT NULL";

   private final XxiRepositoryExecutor db;

   public LicensesCheckRepository( XxiRepositoryExecutor db ) {
      this.db = db;
   }

   /** */
   private List<Integer> readAvailableLicenses( TaskContext tc, List<Integer> licensesList )
   {
      try( PreparedStatement ps = tc.getConnection().prepareStatement(
           AVAILABLE_LICENSES_SQL
           /*
           "SELECT coalesce(array_agg(lics.num), ARRAY[]::int4[]) \n" +
           "  FROM unnest(?) AS lics(num)\n" +
           " WHERE QTRN.Get_Bank_Name(issc => lics.num) IS NOT NULL"
            */
         )
      )
      {
         ps.setArray( 1, ps.getConnection().createArrayOf("int4", licensesList.toArray() ));

         try( ResultSet rs  = ps.executeQuery() ) {

               if( !rs.next() )
                   throw new NoSuchElementException("lic list is empty");

              Array a = rs.getArray(1);

              return Arrays.asList( (Integer[])a.getArray() );
         }

      }
      catch( SQLException e ) {
         throw Errors.dbError( "readAvailableLicenses", e, U.toMap( "repository", getClass().getName() ) );
      }

      /*
      SQLDataSet<Integer> dsNums = null;
      try
      {
         dsNums = new SQLDataSet<>( tc, Integer.class )
            .queryAllRows()
            .sql("SELECT array_agg(lics.num) \n" +
                        "  FROM unnest(ARRAY[?]) AS lics(num)\n" +
                        " WHERE QTRN.Get_Bank_Name(issc => lics.num) IS NOT NULL")
            .rowMapper( (rs,n) -> rs.getInt(1) )
                 .set( 0, licensesList )
            .execute();
      }
      catch( DataSetException e ) {
         throw Errors.dbError("LICENSES_CHECK_REPOSITORY error on read lic list", e, U.toMap( "repository", getClass().getName() ) );
      }
      */

      //return List.copyOf( dsNums.getRows() );
   }

   private static List<Integer> readOracleAvailableLicenses(TaskContext tc) throws SQLException
   {
      List<Integer> licenses = new ArrayList<>();
      try (PreparedStatement statement = tc.getConnection().prepareStatement(AVAILABLE_LICENSES_SQL);
           ResultSet rows = statement.executeQuery()) {
         while (rows.next()) {
            int licenseId = rows.getInt(1);
            if (!rows.wasNull())
               licenses.add(licenseId);
         }
      }
      return licenses;
   }

   /** */
   public Set<Integer> getAvailableLicenses()
   {
      List<Integer> licenses = db.execute("getAvailableLicenses", Map.of(),
            tc -> tc.isOracle() ? readOracleAvailableLicenses(tc) : readAvailableLicenses(tc, new ArrayList<>()));
      return new TreeSet<>(licenses);
   }
}
