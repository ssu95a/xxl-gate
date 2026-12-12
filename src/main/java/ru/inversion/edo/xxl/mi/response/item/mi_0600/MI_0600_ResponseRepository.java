package ru.inversion.edo.xxl.mi.response.item.mi_0600;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Repository;
import ru.inversion.edo.xxl.mi.response.MiAsyncResponse;
import ru.inversion.edo.xxl.mi.response.item.AbstractMiItemResultRepository;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.mi.transport.async.model.MiAsyncItemResult;

import java.net.URL;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * ВС 601/603/611, MI -> XXL -> БД. ITEM_RESULT на исходящий ZIP.
 * Общий обработчик результатов вызывает MI_0600_Api.apply_Item_Result по этой привязке.
 */
@Repository
public class MI_0600_ResponseRepository extends AbstractMiItemResultRepository
{
   private static final Set<Integer> INF_IDS = Set.of(601, 603, 611);

   private static final URL DEF_XML = MI_0600_ResponseRepository.class.getResource("plsql/def.xml");
   private static final DateTimeFormatter ORACLE_RESPONSE_TIME =
         DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSSSSS xxx", Locale.ROOT);

   /** Подключает общую обработку результатов MI и запись в БД. */
   public MI_0600_ResponseRepository(XxiRepositoryExecutor db, ObjectMapper objectMapper )
   {
      super(db, objectMapper);
   }

   /** Регистрирует ВС исходящих ZIP, к которым применяются результаты MI. */
   @Override
   public Set<Integer> infIds()
   {
      return INF_IDS;
   }

   /** Подключает JDBC-привязку MI_0600_Api.apply_Item_Result. */
   @Override
   protected URL defXml()
   {
      return DEF_XML;
   }

   /** Имя операции записи ITEM_RESULT для диагностики. */
   @Override
   protected String operationName()
   {
      return "MI_0600.applyItemResponse";
   }

   /** UUID и время передаём строками для Oracle JDBC. Смещение времени сохраняет TO_TIMESTAMP_TZ. */
   @Override
   protected void customizeParameters(Map<String, Object> parameters, MiAsyncResponse response,
                                      MiAsyncItemResult item, int index, boolean success)
   {
      parameters.put("request_uuid", Objects.toString(response.originalRequestId(), null));
      parameters.put("message_uuid", Objects.toString(response.messageId(), null));
      parameters.put("item_uuid", Objects.toString(item.itemExternalUuid(), null));
      var occurredAt = item.occurredAt();
      parameters.put("response_time", occurredAt == null ? null : ORACLE_RESPONSE_TIME.format(occurredAt));
   }
}
