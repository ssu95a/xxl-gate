package ru.inversion.edo.xxl.mi.business.handlers;

import org.springframework.stereotype.Repository;
import ru.inversion.edo.xxl.mi.business.AbstractMiBusinessRepository;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;

import java.io.ByteArrayInputStream;
import java.net.URL;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Repository
public class Repository_202 extends AbstractMiBusinessRepository {

   private static final URL DEF_XML = Repository_202.class.getResource("plsql/def.xml");
   private static final DateTimeFormatter ORACLE_REQUEST_TIME =
         DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSSSSS xxx", Locale.ROOT);
   private static final String DEPOSIT_PRINT_SQL = """
         SELECT r.req_id, i.itm_id, i.dog_id,
                CASE WHEN i.pdf_created_at IS NOT NULL OR i.contract_pdf IS NOT NULL THEN 1 ELSE 0 END pdf_ready
           FROM mi_req r
           JOIN mi_0202 i ON i.req_id = r.req_id
          WHERE r.inf_id = 202 AND r.original_req_uuid = ? AND i.dog_id IS NOT NULL
         """;
   private static final String STORE_PDF_SQL = """
         UPDATE mi_0202
            SET contract_pdf = ?, pdf_created_at = SYSTIMESTAMP
          WHERE itm_id = ? AND req_id = ? AND dog_id = ?
            AND contract_pdf IS NULL AND pdf_created_at IS NULL
         """;
   private static final String PDF_EXISTS_SQL = """
         SELECT 1 FROM mi_0202 WHERE itm_id = ? AND req_id = ? AND dog_id = ?
            AND (contract_pdf IS NOT NULL OR pdf_created_at IS NOT NULL)
         """;

   protected Repository_202(XxiRepositoryExecutor db ) {
      super(db);
   }

   @Override
   public Set<Integer> infIds( )
   {
      return Set.of(202);
   }

   /** Ищет зафиксированный вклад по исходному UUID того же запроса MI. */
   DepositPrint findDepositPrint(UUID originalRequestId)
   {
      return db.execute("MI_0202.find_Deposit_Print",
            Map.of("inf_id", 202, "original_request_uuid", originalRequestId), tc -> {
         try (var query = tc.getConnection().prepareStatement(DEPOSIT_PRINT_SQL)) {
            query.setString(1, originalRequestId.toString());
            try (var rows = query.executeQuery()) {
               if (!rows.next()) {
                  return null;
               }
               var deposit = new DepositPrint(rows.getLong("req_id"), rows.getLong("itm_id"),
                     rows.getLong("dog_id"), rows.getInt("pdf_ready") == 1);
               if (rows.next()) {
                  throw new SQLException("Найдено несколько вкладов для одного запроса ВС 202");
               }
               return deposit;
            }
         }
      });
   }

   /** Фиксирует первый PDF и дату его формирования в строке исходной заявки. */
   void saveContractPdf(DepositPrint deposit, byte[] pdf)
   {
      db.executeVoid("MI_0202.save_Contract_Pdf",
            Map.of("inf_id", 202, "req_id", deposit.reqId(), "itm_id", deposit.itemId(), "dog_id", deposit.dogId()), tc -> {
         configureTransaction(tc);
         int updated;
         try (var body = new ByteArrayInputStream(pdf);
              var update = tc.getConnection().prepareStatement(STORE_PDF_SQL)) {
            update.setBlob(1, body, pdf.length);
            update.setLong(2, deposit.itemId());
            update.setLong(3, deposit.reqId());
            update.setLong(4, deposit.dogId());
            updated = update.executeUpdate();
         }
         if (updated == 1) {
            tc.commit();
         } else if (updated != 0 || !hasStoredPdf(tc, deposit)) {
            throw new SQLException("Не удалось сохранить PDF в MI_0202 для ITM_ID=" + deposit.itemId());
         }
      });
   }

   private static boolean hasStoredPdf(TaskContext tc, DepositPrint deposit) throws SQLException
   {
      try (var query = tc.getConnection().prepareStatement(PDF_EXISTS_SQL)) {
         query.setLong(1, deposit.itemId());
         query.setLong(2, deposit.reqId());
         query.setLong(3, deposit.dogId());
         try (var rows = query.executeQuery()) {
            return rows.next();
         }
      }
   }

   record DepositPrint(long reqId, long itemId, long dogId, boolean pdfReady) {}

   @Override
   protected void configureTransaction(TaskContext tc)
   {
      if( tc.isAutoCommit() )
          tc.setAutoCommit(false);
   }

   @Override
   protected Object bindInput( Object value )
   {
      if( value instanceof OffsetDateTime requestTime )
      {
         int offsetSeconds = requestTime.getOffset().getTotalSeconds();

         // Смещения со секундами и за пределами обычных часовых поясов передаём в UTC.
         if( offsetSeconds % 60 != 0 || offsetSeconds < -12 * 3600 || offsetSeconds > 14 * 3600 )
             requestTime = requestTime.withOffsetSameInstant(ZoneOffset.UTC);

         return ORACLE_REQUEST_TIME.format(requestTime);

      }

      return value instanceof UUID uuid ? uuid.toString() : value;
   }

   @Override
   protected URL defXml() {
      return DEF_XML;
   }

   @Override
   protected String operationName() {
      return "MI_0202.apply_Request";
   }

   @Override
   protected String callName()
   {
      return "MI_0202.apply_Request";
   }
}
