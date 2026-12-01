import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.DoublePredicate;
import java.util.function.IntPredicate;
import java.util.function.Predicate;

public class DeviceFileReader {
    private String filePath;

    // Статистика поиска (п. 5)
    private int objectsFound = 0;
    private int fieldsRead = 0;
    private int fieldsMissing = 0;

    public DeviceFileReader(String filePath) {
        this.filePath = filePath;
    }

    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    public String getFilePath() {
        return filePath;
    }

    public List<CommunicationDevice> readDevices() {
        List<CommunicationDevice> loadedDevices = new ArrayList<>();

        objectsFound = 0;
        fieldsRead = 0;
        fieldsMissing = 0;

        // Абсолютный путь: не зависим от текущего рабочего каталога и видим,
        // какой именно файл не найден.
        Path path = Paths.get(filePath).toAbsolutePath().normalize();
        if (!Files.exists(path)) {
            System.out.println("Ошибка: файл не найден: " + path);
            printStats();
            return loadedDevices;
        }

        // Явно UTF-8: не зависим от кодировки платформы (на Windows это может быть Cp1251).
        try (BufferedReader br = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            boolean firstLine = true;
            Map<String, String> currentProps = new LinkedHashMap<>();

            while ((line = br.readLine()) != null) {
                if (firstLine) {
                    // Срезаем UTF-8 BOM, который любят добавлять редакторы Windows,
                    // иначе первый ключ станет "\uFEFFType" и блок потеряется.
                    if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                        line = line.substring(1);
                    }
                    firstLine = false;
                }
                line = line.trim();

                if (line.isEmpty()) {
                    if (!currentProps.isEmpty()) {
                        parseAndCreateDevice(currentProps, loadedDevices);
                        currentProps.clear();
                    }
                    continue;
                }

                String[] parts = line.split(":", 2);
                if (parts.length == 2) {
                    String key = parts[0].trim();
                    String value = stripTrailingComma(parts[1].trim());
                    currentProps.put(key, value);
                } else {
                    System.out.println("Предупреждение: строка без ':' пропущена: \"" + line + "\"");
                }
            }

            if (!currentProps.isEmpty()) {
                parseAndCreateDevice(currentProps, loadedDevices);
            }

        } catch (IOException e) {
            System.out.println("Ошибка при чтении файла " + path + ": " + e.getMessage());
        }

        printStats();
        return loadedDevices;
    }

    private void printStats() {
        System.out.println("\n--- СТАТИСТИКА ЧТЕНИЯ ---");
        System.out.println("Успешно создано объектов: " + objectsFound);
        System.out.println("Успешно прочитано свойств: " + fieldsRead);
        System.out.println("Потеряно/не найдено свойств: " + fieldsMissing);
    }

    private void parseAndCreateDevice(Map<String, String> props, List<CommunicationDevice> targetList) {
        String type = props.get("Type");
        if (type == null) {
            System.out.println("Предупреждение: пропущен блок без указания Type.");
            return;
        }

        String man = props.get("Manufacturer");
        String mod = props.get("Model");
        String manValue = (man == null || man.isBlank()) ? "Unknown" : man;
        String modValue = (mod == null || mod.isBlank()) ? "Unknown" : mod;
        String label = type + " (" + modValue + ")";

        CommunicationDevice device = null;
        Set<String> knownKeys = new HashSet<>(Set.of("Type", "Manufacturer", "Model"));

        if (type.equalsIgnoreCase("Smartphone")) {
            Smartphone sm = new Smartphone(manValue, modValue);
            knownKeys.addAll(Set.of("BatteryLevel", "ScreenSize", "OsVersion"));

            advance(props.containsKey("BatteryLevel")
                    && applyInt(label, "BatteryLevel", props.get("BatteryLevel"), sm::setBatteryLevel));
            advance(props.containsKey("ScreenSize")
                    && applyDouble(label, "ScreenSize", props.get("ScreenSize"), sm::setScreenSize));
            advance(props.containsKey("OsVersion")
                    && applyString(props.get("OsVersion"), sm::setOsVersion));

            device = sm;
        } else if (type.equalsIgnoreCase("Radio")) {
            Radio r = new Radio(manValue, modValue);
            knownKeys.addAll(Set.of("Frequency", "VolumeLevel", "HasAntenna"));

            advance(props.containsKey("Frequency")
                    && applyDouble(label, "Frequency", props.get("Frequency"), r::setFrequency));
            advance(props.containsKey("VolumeLevel")
                    && applyInt(label, "VolumeLevel", props.get("VolumeLevel"), r::setVolumeLevel));
            advance(props.containsKey("HasAntenna")
                    && applyBoolean(label, "HasAntenna", props.get("HasAntenna"), r::setHasAntenna));

            device = r;
        } else if (type.equalsIgnoreCase("SatellitePhone")) {
            SatellitePhone sp = new SatellitePhone(manValue, modValue);
            knownKeys.addAll(Set.of("SatelliteNetwork", "SignalStrength", "IsRoaming"));

            advance(props.containsKey("SatelliteNetwork")
                    && applyString(props.get("SatelliteNetwork"), sp::setSatelliteNetwork));
            advance(props.containsKey("SignalStrength")
                    && applyInt(label, "SignalStrength", props.get("SignalStrength"), sp::setSignalStrength));
            advance(props.containsKey("IsRoaming")
                    && applyBoolean(label, "IsRoaming", props.get("IsRoaming"), sp::setIsRoaming));

            device = sp;
        } else {
            System.out.println("Предупреждение: неизвестный тип устройства \"" + type + "\" — блок пропущен.");
        }

        if (device != null) {
            // Применяем через сеттеры: fieldsRead увеличится только если значение реально установилось
            advance(man != null && !man.isBlank() && device.setManufacturer(man));
            advance(mod != null && !mod.isBlank() && device.setModel(mod));

            for (String key : props.keySet()) {
                if (!knownKeys.contains(key)) {
                    System.out.println("Предупреждение: " + label
                            + " — неизвестное свойство \"" + key + "\" проигнорировано.");
                }
            }

            targetList.add(device);
            objectsFound++;
        }
    }

    // Считает поле прочитанным только если значение реально применилось.
    private void advance(boolean ok) {
        if (ok) {
            fieldsRead++;
        } else {
            fieldsMissing++;
        }
    }

    private boolean applyInt(String label, String key, String raw, IntPredicate setter) {
        Integer value = parseIntSafe(raw);
        if (value == null) {
            System.out.println("Предупреждение: " + label + ", поле " + key
                    + " — не целое число: \"" + raw + "\"");
            return false;
        }
        // Сеттер сам печатает причину, если значение не прошло валидацию.
        return setter.test(value);
    }

    private boolean applyDouble(String label, String key, String raw, DoublePredicate setter) {
        Double value = parseDoubleSafe(raw);
        if (value == null) {
            System.out.println("Предупреждение: " + label + ", поле " + key
                    + " — не число: \"" + raw + "\"");
            return false;
        }
        return setter.test(value);
    }

    private boolean applyString(String raw, Predicate<String> setter) {
        return setter.test(raw);
    }

    private boolean applyBoolean(String label, String key, String raw, Consumer<Boolean> setter) {
        Boolean value = parseBooleanSafe(raw);
        if (value == null) {
            System.out.println("Предупреждение: " + label + ", поле " + key
                    + " — ожидалось true/false: \"" + raw + "\"");
            return false;
        }
        setter.accept(value);
        return true;
    }

    private Integer parseIntSafe(String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Double parseDoubleSafe(String raw) {
        // Принимаем и "101,5", и "101.5" (десятичная запятая в русской локали).
        try {
            return Double.parseDouble(raw.trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Boolean parseBooleanSafe(String raw) {
        String value = raw.trim().toLowerCase();
        if (value.equals("true") || value.equals("да") || value.equals("1")) {
            return true;
        }
        if (value.equals("false") || value.equals("нет") || value.equals("0")) {
            return false;
        }
        return null;
    }

    private String stripTrailingComma(String value) {
        if (value.endsWith(",")) {
            return value.substring(0, value.length() - 1).trim();
        }
        return value;
    }
}
