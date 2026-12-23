package ru.inversion.edo.xxl.mi.internal.handlers.lic;

import org.springframework.stereotype.Repository;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;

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
      try (PreparedStatement statement = tc.getConnection().prepareStatement( tc.isOracle() ? AVAILABLE_LICENSES_SQL_ORA : AVAILABLE_LICENSES_SQL_PG );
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
            LicensesCheckRepository::readAvailableLicenses);
      return new TreeSet<>(licenses);
   }
}
