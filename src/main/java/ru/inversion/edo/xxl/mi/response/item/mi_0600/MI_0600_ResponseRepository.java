package ru.inversion.edo.xxl.mi.response.item.mi_0600;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Repository;
import ru.inversion.edo.xxl.mi.response.item.AbstractMiItemResultRepository;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;

import java.net.URL;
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
}