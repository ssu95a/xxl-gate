package ru.inversion.edo.xxl.xxi.command.response;

import ru.inversion.edo.xxl.transport.PayloadDto;
import ru.inversion.edo.xxl.xxi.repo.PRsp;

import java.util.Map;
import java.util.Optional;

/** Подготавливает payload и заголовки ответа из БД перед отправкой в MI. */
@FunctionalInterface
public interface XxiResponsePreprocessor
{
   /** Пустой результат сохраняет исходный JSON ответа. */
   Optional<PreparedResponse> prepare(PRsp response, String payload);

   record PreparedResponse(PayloadDto payload, Map<String, Object> headers) {}
}
