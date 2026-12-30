package ru.inversion.edo.xxl.mi.business.handlers;

import org.springframework.stereotype.Repository;
import ru.inversion.edo.xxl.mi.business.AbstractMiBusinessRepository;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.edo.xxl.xxi.print.DogPrintRepository.PrintPaths;
import ru.inversion.tc.TaskContext;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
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

   private static final DateTimeFormatter ORACLE_REQUEST_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSSSSS xxx", Locale.ROOT);

   private static final String SENT_RESPONSE_SQL = """
         SELECT r.req_id, s.itm_id, s.rsp_id, s.result_code
           FROM mi_req r
           JOIN mi_rsp s ON s.req_id = r.req_id
          WHERE r.inf_id = 202 AND r.original_req_uuid = ? AND s.status_cd = 2
         """;

   private static final String CONTRACT_PDF_SQL = """
         SELECT req_id, dog_id,
                CASE WHEN pdf_created_at IS NOT NULL THEN 1 ELSE 0 END AS pdf_created,
                contract_pdf
           FROM mi_0202
          WHERE itm_id = ?
         """;
   private static final String STORE_PDF_SQL = """
         UPDATE mi_0202
            SET contract_pdf = ?, pdf_created_at = SYSTIMESTAMP
          WHERE itm_id = ? AND req_id = ? AND dog_id = ?
            AND contract_pdf IS NULL AND pdf_created_at IS NULL
         """;

   private static final String TEMPLATE_PATH_PROPERTY = "MI_0202_AGR_TEXT_TEMPLATE_PATH";
   private static final String REPORT_JAR_PATH_PROPERTY = "MI_0202_AGR_TEXT_REPORT_JAR_PATH";

   protected Repository_202(XxiRepositoryExecutor db ) {
      super(db);
   }

   @Override
   public Set<Integer> infIds( )
   {
      return Set.of(202);
   }

   /** Читает подтверждённый MI_RSP со статусом SENT по исходному UUID того же запроса ВС 202. */
   SentResponse findSentResponse(UUID originalRequestId)
   {
      return db.execute("MI_0202.find_Sent_Response",
              Map.of("inf_id", 202, "original_request_uuid", originalRequestId), tc -> {
         try (var query = tc.getConnection().prepareStatement(SENT_RESPONSE_SQL))
         {
            query.setString(1, originalRequestId.toString());

            try( var rows = query.executeQuery() )
            {
               if( !rows.next() )
                   return null;

               var response = new SentResponse(
                  rows.getLong("req_id"),
                  rows.getLong("itm_id"),
                  rows.getLong("rsp_id"),
                  rows.getString("result_code")
               );

               if( rows.next() )
                   throw new SQLException("Найдено несколько отправленных ответов для одного запроса ВС 202");

               return response;
            }
         }
      });
   }

   record SentResponse(long reqId, long itemId, long rspId, String resultCode) {}

   /** Читает PDF по ITM_ID. Возвращённый поток живёт независимо от Oracle-сессии. */
   ContractPdf findContractPdf(long itemId)
   {
      return db.execute("MI_0202.find_Contract_Pdf", Map.of("inf_id", 202, "itm_id", itemId), tc -> {
         try (var query = tc.getConnection().prepareStatement(CONTRACT_PDF_SQL)) {
            query.setLong(1, itemId);
            try (var rows = query.executeQuery()) {
               if (!rows.next()) {
                  return null;
               }

               long reqId = rows.getLong("req_id");
               long dogId = rows.getLong("dog_id");
               boolean created = rows.getInt("pdf_created") == 1;
               try (InputStream blob = rows.getBinaryStream("contract_pdf")) {
                  if (blob == null) {
                     return new ContractPdf(reqId, dogId, created, null);
                  }
                  byte[] bytes = blob.readAllBytes();
                  if (bytes.length == 0) {
                     throw new SQLException("Пустой CONTRACT_PDF в MI_0202 для ITM_ID=" + itemId);
                  }
                  return new ContractPdf(reqId, dogId, created, new ByteArrayInputStream(bytes));
               }
            }
         }
      });
   }

   /** Фиксирует первый PDF и дату печати. Поток закрывает вызывающая сторона. */
   void saveContractPdf(long itemId, ContractPdf contract, InputStream pdf, long pdfSize)
   {
      db.executeVoid("MI_0202.save_Contract_Pdf",
            Map.of("inf_id", 202, "req_id", contract.reqId(), "itm_id", itemId, "dog_id", contract.dogId()), tc -> {
         configureTransaction(tc);
         int updated;
         try (var update = tc.getConnection().prepareStatement(STORE_PDF_SQL)) {
            update.setBlob(1, pdf, pdfSize);
            update.setLong(2, itemId);
            update.setLong(3, contract.reqId());
            update.setLong(4, contract.dogId());
            updated = update.executeUpdate();
         }
         if (updated == 1) {
            tc.commit();
         } else if (updated != 0) {
            throw new SQLException("Обновлено несколько строк MI_0202 для ITM_ID=" + itemId);
         }
      });
   }

   record ContractPdf(long reqId, long dogId, boolean created, InputStream content) {}

   /** Читает настройки файлов печати ВС 202 на сессии подготовки договора. */
   PrintPaths readPrintPaths(TaskContext tc) throws SQLException
   {
      try (var query = tc.getConnection().prepareStatement("""
            SELECT MI_Prp.get_Inf_Property(202, ?, NULL),
                   MI_Prp.get_Inf_Property(202, ?, NULL)
              FROM dual
            """)) {
         query.setString(1, TEMPLATE_PATH_PROPERTY);
         query.setString(2, REPORT_JAR_PATH_PROPERTY);
         try (var rows = query.executeQuery()) {
            if (!rows.next()) {
               throw new SQLException("Не удалось прочитать пути файлов печати ВС 202 из MI_Prp");
            }
            return new PrintPaths(rows.getString(1), rows.getString(2));
         }
      }
   }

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
