package ru.inversion.edo.xxl.xxi.repo;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import ru.inversion.db.DBSingleResult;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;

/** Конфигурация видов сведений из MI_INF для маршрутизации между XXI и MI. */
@Repository
@RequiredArgsConstructor
public class InfRepository {

   private static final String INF_ID_BY_NAMESPACE =
         "SELECT inf_id FROM mi_inf WHERE namespace_inf = :namespace";

   private final XxiRepositoryExecutor db;

   /** Загружает вид сведений по ID в отдельной сессии. */
   public PInf getInf(int infId)
   {
      return db.execute("InfRepository.getInf", Map.of("inf_id", infId), tc -> getInf(tc, infId));
   }

   /** Загружает конфигурацию Oracle или PG в сессии вызывающей стороны. */
   public PInf getInf(TaskContext tc, int infId) throws SQLException
   {
      return new DBSingleResult<>(tc, PInfSql.class, PInf.class)
            .queryName("PInfSql.byId")
            .set(0, infId)
            .mapper((row, rowNumber) -> mapInf(row))
            .execute()
            .orElseThrow(() -> Errors.infNotFound(infId));
   }

   /** Находит вид сведений по точному namespace входящего сообщения MI. */
   public Integer findInfIdByNamespace(String namespace)
   {
      if (namespace == null || namespace.isEmpty())
         return null;

      return db.execute("InfRepository.findInfIdByNamespace", Map.of("namespace_inf", namespace),
            tc -> new DBSingleResult<Object, Integer>(tc, Integer.class)
                  .sql(INF_ID_BY_NAMESPACE)
                  .set("namespace", namespace)
                  .execute()
                  .orElse(null));
   }

   /** Одинаковая проекция для обеих БД. Роли MI_INF — −1 инициатор, +1 ответчик. */
   static PInf mapInf(ResultSet row) throws SQLException
   {
      int infId = row.getInt("inf_id");
      if (infId <= 0)
         throw new SQLException("MI_INF invalid INF_ID");

      int wspId = row.getInt("wsp_id");
      if (wspId <= 0)
         throw new SQLException("MI_INF invalid WSP_ID: inf_id=" + infId);

      int initiatorCode = row.getInt("initiator_cd");
      if (initiatorCode != -1 && initiatorCode != 1)
         throw new SQLException("MI_INF invalid INITIATOR_CD: inf_id=" + infId);

      PInf inf = new PInf();
      inf.setInfId(infId);
      inf.setWspId(wspId);
      inf.setInitiator(initiatorCode == -1);
      inf.setName(row.getString("name_inf"));
      inf.setNamespace(row.getString("namespace_inf"));
      inf.setRequestQueue(row.getString("request_queue"));
      inf.setResponseQueue(row.getString("response_queue"));
      return inf;
   }
}
