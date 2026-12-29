package ru.inversion.edo.xxl.mi.business.handlers;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.edo.xxl.xxi.print.DogPrintRenderer;
import ru.inversion.edo.xxl.xxi.print.DogPrintRepository;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Подготовка PDF договора для ВС 202. Oracle-сессия закрывается до запуска рендерера. */
@Service
public final class DogPrintService {
    private static final Logger LOG = LoggerFactory.getLogger(DogPrintService.class);
    private static final String PROPERTY_PREFIX = "xxl.mi-0202.print.";
    private static final String OPERATION = "MI_0202.print_Dog";
    private static final byte[] PDF_HEADER = {'%', 'P', 'D', 'F', '-'};
    private static final int RENDERER_LOG_LIMIT = 4_096;

    private final Repository_202 repository;
    private final XxiRepositoryExecutor db;
    private final Environment environment;
    private final ResourceLoader resources;
    private final Object[] printLocks = IntStream.range(0, 64).mapToObj(index -> new Object()).toArray();

    DogPrintService(Repository_202 repository, XxiRepositoryExecutor db, Environment environment, ResourceLoader resources) {
        this.repository = repository;
        this.db = db;
        this.environment = environment;
        this.resources = resources;
    }

    /** Возвращает PDF из MI_0202. При первой печати сохраняет файл до возврата потока. */
    public InputStream getOrCreate(long itemId) {
        if (itemId <= 0) {
            throw new IllegalArgumentException("Недопустимый ITM_ID для печати договора ВС 202: " + itemId);
        }

        Object printLock = printLocks[Math.floorMod(Long.hashCode(itemId), printLocks.length)];
        synchronized (printLock) {
            var contract = repository.findContractPdf(itemId);
            if (contract == null) {
                throw printFailure(itemId, "В MI_0202 не найдена строка для печати договора ВС 202");
            }
            if (contract.content() != null) {
                return contract.content();
            }
            if (contract.created()) {
                throw printFailure(itemId, "PDF договора ВС 202 отсутствует, хотя дата печати сохранена");
            }
            if (contract.dogId() <= 0) {
                throw printFailure(itemId, "В MI_0202 отсутствует DOG_ID для печати договора ВС 202");
            }

            repository.saveContractPdf(itemId, contract, render(itemId, contract.dogId()));

            // Если PDF успел сохранить другой экземпляр XXL, возвращаем сохранённый им файл.
            var stored = repository.findContractPdf(itemId);
            if (stored == null || stored.content() == null) {
                throw printFailure(itemId, "Не удалось получить сохранённый PDF договора ВС 202");
            }
            return stored.content();
        }
    }

    private static RuntimeException printFailure(long itemId, String message) {
        return Errors.payloadBuildFailed(message, null,
                Map.of("inf_id", 202, "itm_id", itemId, "operation", OPERATION));
    }

    private byte[] render(long itemId, long dogId) {
        Map<String, Object> context = Map.of(
                "inf_id", 202, "itm_id", itemId, "dog_id", dogId, "operation", OPERATION);
        PrintSettings settings;
        try {
            settings = readSettings();
        } catch (IllegalArgumentException | IllegalStateException | IOException failure) {
            throw Errors.config("Некорректная конфигурация печати договора ВС 202", failure, context);
        }

        Path work = null;
        try {
            work = Files.createTempDirectory("xxl-202-print-").toAbsolutePath();
            Path spool = work.resolve("contract.spool");
            DogPrintRepository.PreparedPrint prepared = db.execute(OPERATION, context, tc -> {
                if (tc.isAutoCommit()) {
                    tc.setAutoCommit(false);
                }
                return settings.repository().prepare(tc, dogId, spool);
            });

            byte[] pdf = renderInChild(settings, prepared, work);
            LOG.info("PDF договора ВС 202 сформирован: dog_id={}, bytes={}", dogId, pdf.length);
            return pdf;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw Errors.payloadBuildFailed("Печать договора ВС 202 прервана", failure, context);
        } catch (IOException failure) {
            throw Errors.payloadBuildFailed("Не удалось сформировать PDF договора ВС 202", failure, context);
        } finally {
            if (work != null) {
                cleanWorkDirectory(work, dogId);
            }
        }
    }

    private PrintSettings readSettings() throws IOException {
        int timeout = Integer.parseInt(environment.getProperty(PROPERTY_PREFIX + "timeout-seconds", "120"));
        if (timeout <= 0) {
            throw new IllegalArgumentException(PROPERTY_PREFIX + "timeout-seconds должен быть больше нуля");
        }

        var repository = new DogPrintRepository(
                xmlResource("dog-xml"), xmlResource("config-xml"), xmlResource("cursor-xml"));
        return new PrintSettings(timeout, repository);
    }

    private static Set<Path> printSearchDirectories() {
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
                    LOG.debug("Некорректный каталог PATH при поиске файлов печати", invalidEntry);
                }
            }
        }
        return directories;
    }

    private static Path findPrintFile(String databasePath, PrintFile file, Set<Path> directories) throws IOException {
        Path configured;
        try {
            configured = Path.of(databasePath == null || databasePath.isBlank() ? file.defaultName : databasePath);
        } catch (InvalidPathException failure) {
            throw new IOException("Некорректный путь к файлу печати из БД: " + databasePath, failure);
        }
        Path name = configured.getFileName();
        if (name == null || name.toString().equals(".") || name.toString().equals("..")) {
            throw new IOException("В пути файла печати отсутствует имя файла: " + configured);
        }

        var candidates = new LinkedHashSet<Path>();
        if (configured.isAbsolute()) {
            candidates.add(configured);
        }
        for (Path directory : directories) {
            candidates.add(directory.resolve(name));
        }

        var notFound = new IOException("Не найден подходящий файл печати " + configured
                + ". Проверены путь из БД, каталог XXL и PATH процесса");
        for (Path candidate : candidates) {
            if (!Files.isRegularFile(candidate) || !Files.isReadable(candidate)) {
                continue;
            }
            try {
                if (file == PrintFile.REPORT_JAR) {
                    verifyReportJar(candidate);
                }
                if (configured.isAbsolute() && !candidate.equals(configured)) {
                    LOG.warn("Файл печати по пути из БД недоступен: {}. Используется {}", configured, candidate);
                }
                return candidate;
            } catch (IOException invalidFile) {
                notFound.addSuppressed(invalidFile);
            }
        }
        throw notFound;
    }

    private static void verifyReportJar(Path candidate) throws IOException {
        try (var jar = new JarFile(candidate.toFile())) {
            if (jar.getJarEntry("ru/inversion/altreports/ReportBuilder.class") == null
                    || jar.getJarEntry("com/spire/doc/Document.class") == null
                    || jar.getJarEntry("com/spire/doc/FileFormat.class") == null) {
                throw new IOException("В архиве отсутствуют классы печати: " + candidate);
            }
        }
    }

    private URL xmlResource(String name) throws IOException {
        var resource = resources.getResource(requiredProperty(name));
        if (!resource.exists()) {
            throw new IOException("XML печати не найден: " + resource.getDescription());
        }
        return resource.getURL();
    }

    private String requiredProperty(String name) {
        return environment.getRequiredProperty(PROPERTY_PREFIX + name);
    }

    private static byte[] renderInChild(PrintSettings settings, DogPrintRepository.PreparedPrint prepared, Path work)
            throws IOException, InterruptedException {
        Set<Path> directories = printSearchDirectories();
        Path template = findPrintFile(prepared.templateName(), PrintFile.TEMPLATE, directories);
        Path engine = findPrintFile(prepared.reportJarPath(), PrintFile.REPORT_JAR, directories);
        Path pdf = work.resolve("contract.pdf");
        Path log = work.resolve("renderer.log");

        String className = DogPrintRenderer.class.getName();
        Path classFile = work.resolve(className.replace('.', '/') + ".class");
        Files.createDirectories(classFile.getParent());
        try (var source = DogPrintRenderer.class.getResourceAsStream("DogPrintRenderer.class")) {
            if (source == null) {
                throw new IOException("Класс рендерера PDF недоступен");
            }
            Files.copy(source, classFile);
        }

        String javaName = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", javaName);
        Process child = new ProcessBuilder(java.toString(), "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + work,
                "-cp", work + File.pathSeparator + engine, className,
                prepared.spool().toString(), prepared.charset().name(), template.toString(), pdf.toString())
                .directory(work.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();

        try {
            child.getOutputStream().close();
            if (!child.waitFor(settings.timeout(), TimeUnit.SECONDS)) {
                throw new IOException("Рендерер PDF не завершился за " + settings.timeout() + " сек.");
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
            LOG.warn("Не удалось очистить рабочий каталог печати договора ВС 202: dog_id={}", dogId, failure);
        }
    }

    private enum PrintFile {
        TEMPLATE("DJ_015_49.dot"),
        REPORT_JAR("ap_report.jar");

        private final String defaultName;

        PrintFile(String defaultName) {
            this.defaultName = defaultName;
        }
    }

    private record PrintSettings(int timeout, DogPrintRepository repository) {}
}
