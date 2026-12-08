package ru.inversion.edo.xxl.xxi.command.mi_0054;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.mi.Wsp54Namespaces;
import ru.inversion.edo.xxl.transport.PayloadDto;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class MI_0056_Repository
{
   private static final String PAYLOAD_SQL = "SELECT PAYLOAD FROM MI_0054 WHERE REQ_ID = ?";

   private final XxiRepositoryExecutor db;

   public PayloadDto loadResponse(long reqId)
   {
      Map<String, Object> context = Map.of("req_id", reqId, "inf_id", Wsp54Namespaces.REPLY_TO_SIGNAL_INF_ID);

      return db.execute("MI_0056.loadResponse", context, tc -> {
         if (!tc.isOracle())
            throw Errors.config("Отправка ответа ВС 56 требует Oracle", context);

         try (PreparedStatement query = tc.getConnection().prepareStatement(PAYLOAD_SQL))
         {
            query.setLong(1, reqId);
            try (ResultSet rs = query.executeQuery())
            {
               String json = rs.next() ? rs.getString(1) : null;
               if (json == null || json.isBlank())
                  throw Errors.emptyPayloadContainer(reqId, context);

               return PayloadDto.json(json.getBytes(StandardCharsets.UTF_8));
            }
         }
      });
   }
}
