package ru.inversion.edo.xxl.mi.business.handlers;

import org.springframework.stereotype.Repository;
import ru.inversion.edo.xxl.mi.business.AbstractMiBusinessRepository;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;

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
