package ru.inversion.edo.xxl.mi.internal.handlers.mi_0600;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.mi.internal.InternalRequest;
import ru.inversion.edo.xxl.mi.internal.InternalRequestHandler;
import ru.inversion.edo.xxl.mi.internal.InternalResult;
import ru.inversion.utils.U;
import ru.inversion.utils.converter.TypeConverter;

import java.time.LocalDate;
import java.util.Set;

/**
 * WSP 600, MI -> XXL -> БД. Запрос расписания обмена.
 * Возвращает MI признак рабочего дня и его временные границы.
 */
@Component
@RequiredArgsConstructor
public class MI_0600_InternalHandler implements InternalRequestHandler {

   final private MI_0600_InternalRepository repo;

   /** Регистрирует входящий запрос MI mi_0600_get_schedule. */
   @Override
   public Set<String> queryTypes() {
      return Set.of("mi_0600_get_schedule");
   }

   /** Запрашивает расписание на requestedDate и формирует ответ MI. */
   @Override
   public InternalResult handle( InternalRequest request ) {

      ScheduleDayInfo scheduleDayInfo = repo.getSchedule( TypeConverter.convert( request.params().get("requestedDate"), LocalDate.class ));

      // Формат ответа MI: working, allDay, from и to. Без временных границ allDay = true.

      return InternalResult.ok(
         U.toMap(
           "resolvedDate", scheduleDayInfo.resolvedDate(),
            "useSchedule", scheduleDayInfo.useSchedule(),
                "working", scheduleDayInfo.isWorkday(),
                 "allDay", scheduleDayInfo.beginTime() == null && scheduleDayInfo.endTime() == null,
                   "from", scheduleDayInfo.beginTime(),
                     "to", scheduleDayInfo.endTime()
         )
      );
   }
}
