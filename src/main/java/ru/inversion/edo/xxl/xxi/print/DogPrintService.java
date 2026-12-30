package ru.inversion.edo.xxl.xxi.print;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.stereotype.Service;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Печать договора по DOG_ID. Oracle-сессия закрывается до запуска рендерера. */
@Service
@RequiredArgsConstructor
public final class DogPrintService {
    private static final Logger LOG = LoggerFactory.getLogger(DogPrintService.class);
    private static final String OPERATION = "DogPrintService.print";
    private static final String DEFAULT_TEMPLATE = "DJ_015_49.dot";
    private static final String BOOT_CLASS_LOADER = "org.springframework.boot.loader.launch.LaunchedClassLoader";
    private static final String BOOT_PROPERTIES_LAUNCHER = "org.springframework.boot.loader.launch.PropertiesLauncher";
    private static final byte[] PDF_HEADER = {'%', 'P', 'D', 'F', '-'};
    private static final int RENDERER_LOG_LIMIT = 4_096;

    private final XxiRepositoryExecutor db;

    /** Формирует PDF. Вызывающая сторона закрывает результат после чтения. */
    public PrintedPdf print(long dogId, DogPrintRepository repository, int timeoutSeconds) {
        if (dogId <= 0) {
            throw new IllegalArgumentException("Недопустимый DOG_ID для печати договора: " + dogId);
        }
        Map<String, Object> context = Map.of("dog_id", dogId, "operation", OPERATION);
        if (timeoutSeconds <= 0) {
            throw Errors.config("Таймаут печати договора должен быть больше нуля", context);
        }

        Path work = null;
        try {
            work = Files.createTempDirectory("xxl-dog-print-").toAbsolutePath();
            Path spool = work.resolve("contract.spool");
            DogPrintRepository.PreparedPrint prepared = db.execute(OPERATION, context, tc -> {
                if (tc.isAutoCommit()) {
                    tc.setAutoCommit(false);
                }
                return repository.prepare(tc, dogId, spool);
            });

            byte[] pdf = renderInChild(prepared, work, timeoutSeconds);
            LOG.info("PDF договора сформирован: dog_id={}, bytes={}", dogId, pdf.length);
            return new PrintedPdf(new ByteArrayInputStream(pdf), pdf.length);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw Errors.payloadBuildFailed("Печать договора прервана", failure, context);
        } catch (IOException failure) {
            throw Errors.payloadBuildFailed("Не удалось сформировать PDF договора", failure, context);
        } finally {
            if (work != null) {
                cleanWorkDirectory(work, dogId);
            }
        }
    }

    private static Set<Path> templateSearchDirectories() {
        var directories = new LinkedHashSet<Path>();
        directories.add(new ApplicationHome(DogPrintService.class).getDir().toPath().toAbsolutePath());

        String path = System.getenv("PATH");
        if (path != null) {
            for (String part : path.split(Pattern.quote(File.pathSeparator))) {
                String directory = part.strip();
                if (directory.length() > 1 && directory.startsWith("\"") && directory.endsWith("\"")) {
                    directory = directory.substring(1, directory.length() - 1);
                }
                try {
                    Path entry = Path.of(directory);
                    if (entry.isAbsolute()) {
                        directories.add(entry);
                    }
                } catch (InvalidPathException invalidEntry) {
                    LOG.debug("Некорректный каталог PATH при поиске шаблона печати", invalidEntry);
                }
            }
        }
        return directories;
    }

    private static Path findTemplate(String databasePath, Set<Path> directories) throws IOException {
        Path configured;
        try {
            configured = Path.of(databasePath == null || databasePath.isBlank() ? DEFAULT_TEMPLATE : databasePath);
        } catch (InvalidPathException failure) {
            throw new IOException("Некорректный путь к шаблону печати из БД: " + databasePath, failure);
        }
        Path name = configured.getFileName();
        if (name == null || name.toString().equals(".") || name.toString().equals("..")) {
            throw new IOException("В пути шаблона печати отсутствует имя файла: " + configured);
        }

        var candidates = new LinkedHashSet<Path>();
        if (configured.isAbsolute()) {
            candidates.add(configured);
        }
        for (Path directory : directories) {
            candidates.add(directory.resolve(name));
        }

        for (Path candidate : candidates) {
            if (!Files.isRegularFile(candidate) || !Files.isReadable(candidate)) {
                continue;
            }
            if (configured.isAbsolute() && !candidate.equals(configured)) {
                LOG.warn("Шаблон печати по пути из БД недоступен: {}. Используется {}", configured, candidate);
            }
            return candidate;
        }
        throw new IOException("Не найден шаблон печати " + configured
                + ". Проверены путь из БД, каталог XXL и PATH процесса");
    }

    private static String rendererClasspath() {
        var classpath = new StringJoiner(File.pathSeparator);
        // Рендерер запускается в отдельном каталоге. Разрешаем пути относительно рабочего каталога JVM XXL.
        String[] entries = System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator), -1);
        for (String entry : entries) {
            classpath.add(Path.of(entry).toAbsolutePath().toString());
        }
        return classpath.toString();
    }

    private static byte[] renderInChild(DogPrintRepository.PreparedPrint prepared, Path work, int timeoutSeconds)
            throws IOException, InterruptedException {
        Path template = findTemplate(prepared.templateName(), templateSearchDirectories());
        Path pdf = work.resolve("contract.pdf");
        Path log = work.resolve("renderer.log");

        String javaName = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", javaName);
        var command = new ArrayList<>(List.of(java.toString(), "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + work,
                "-cp", rendererClasspath()));
        Class<?> renderer = DogPrintRenderer.class;
        String rendererClass = renderer.getName();
        if (BOOT_CLASS_LOADER.equals(renderer.getClassLoader().getClass().getName())) {
            // PropertiesLauncher получает класс рендерера из BOOT-INF/classes.
            command.add("-Dloader.main=" + rendererClass);
            command.add(BOOT_PROPERTIES_LAUNCHER);
        } else {
            command.add(rendererClass);
        }
        command.addAll(List.of(prepared.spool().toString(), prepared.charset().name(), template.toString(), pdf.toString()));
        Process child = new ProcessBuilder(command)
                .directory(work.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();

        try {
            child.getOutputStream().close();
            if (!child.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                throw new IOException("Рендерер PDF не завершился за " + timeoutSeconds + " сек.");
            }
            if (child.exitValue() != 0) {
                throw new IOException("Код выхода PDF-рендерера " + child.exitValue() + ". " + logTail(log));
            }
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                child.waitFor(5, TimeUnit.SECONDS);
            }
        }

        byte[] result = Files.readAllBytes(pdf);
        if (result.length < PDF_HEADER.length
                || !Arrays.equals(result, 0, PDF_HEADER.length, PDF_HEADER, 0, PDF_HEADER.length)) {
            throw new IOException("Рендерер вернул файл без сигнатуры PDF");
        }
        return result;
    }

    private static String logTail(Path path) throws IOException {
        try (var input = Files.newInputStream(path)) {
            input.skipNBytes(Math.max(0, Files.size(path) - RENDERER_LOG_LIMIT));
            return new String(input.readNBytes(RENDERER_LOG_LIMIT), StandardCharsets.UTF_8).trim();
        }
    }

    private static void cleanWorkDirectory(Path work, long dogId) {
        try {
            Iterable<Path> paths;
            try (var files = Files.walk(work)) {
                paths = files.sorted(Comparator.reverseOrder()).toList();
            }
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
        } catch (IOException failure) {
            LOG.warn("Не удалось очистить рабочий каталог печати договора: dog_id={}", dogId, failure);
        }
    }

    public record PrintedPdf(InputStream content, long size) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            content.close();
        }
    }
}
