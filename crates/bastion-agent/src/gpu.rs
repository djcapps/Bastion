use bastion_proto::GpuInfo;
use std::process::Command;
use std::sync::Mutex;
use std::time::{Duration, Instant};

// All connected devices can share a GPU sample. Limit vendor CLI calls on busy agents.
static CACHE: Mutex<Option<(Instant, Vec<GpuInfo>)>> = Mutex::new(None);

pub fn sample() -> Vec<GpuInfo> {
    let mut cache = CACHE.lock().unwrap_or_else(|e| e.into_inner());
    if let Some((at, rows)) = cache.as_ref() {
        if at.elapsed() < Duration::from_secs(3) {
            return rows.clone();
        }
    }
    let adapters = system_adapters();
    let check_smi = adapters.is_empty() || adapters.iter().any(|(vendor, _)| *vendor == 0x10de);
    let nvidia = if check_smi && !cfg!(target_os = "macos") {
        nvidia_sensors()
    } else {
        Vec::new()
    };
    let rows = merge(adapters, nvidia);
    *cache = Some((Instant::now(), rows.clone()));
    rows
}

fn adapter(name: String, used: Option<u64>, total: Option<u64>, load: Option<u8>) -> GpuInfo {
    GpuInfo {
        name,
        util_pct: load.unwrap_or(0),
        load_unavailable: load.is_none(),
        vram_used_mb: used.unwrap_or(0).min(u32::MAX as u64) as u32,
        vram_used_unavailable: used.is_none(),
        vram_total_mb: total.unwrap_or(0).min(u32::MAX as u64) as u32,
        temp_c: 0,
        power_w: 0.0,
    }
}

fn merge(inventory: Vec<(u32, GpuInfo)>, mut sensors: Vec<GpuInfo>) -> Vec<GpuInfo> {
    if sensors.is_empty() {
        return inventory.into_iter().map(|(_, item)| item).collect();
    }
    let mut rows = Vec::new();
    // A successful nvidia-smi query enumerates physical NVIDIA GPUs, including ones
    // with unavailable sensors. DXGI may retain stale LUIDs for a previously connected
    // card. Prefer a live WDDM counter when supplementing a missing vendor reading.
    let mut inventory = inventory;
    inventory.sort_by_key(|(vendor, gpu)| *vendor == 0x10de && gpu.vram_used_unavailable);
    for (vendor, item) in inventory {
        if vendor != 0x10de {
            rows.push(item);
        } else if let Some(index) = sensors
            .iter()
            .position(|gpu| gpu.name.eq_ignore_ascii_case(&item.name))
        {
            let mut gpu = sensors.remove(index);
            if gpu.vram_used_unavailable {
                gpu.vram_used_mb = item.vram_used_mb;
                gpu.vram_used_unavailable = item.vram_used_unavailable;
            }
            if gpu.vram_total_mb == 0 {
                gpu.vram_total_mb = item.vram_total_mb;
            }
            rows.push(gpu);
        }
    }
    rows.extend(sensors);
    rows
}

fn nvidia_sensors() -> Vec<GpuInfo> {
    let Ok(out) = Command::new("nvidia-smi")
        .args([
            "--query-gpu=name,utilization.gpu,temperature.gpu,memory.used,memory.total,power.draw",
            "--format=csv,noheader,nounits",
        ])
        .output()
    else {
        return Vec::new();
    };
    if !out.status.success() {
        return Vec::new();
    }
    String::from_utf8_lossy(&out.stdout)
        .lines()
        .filter_map(|line| {
            let fields: Vec<_> = line.split(',').map(str::trim).collect();
            if fields.len() != 6 {
                return None;
            }
            let mib = |i: usize| fields[i].parse::<f64>().ok().map(|mb| mb.round() as u64);
            let mut item = adapter(
                fields[0].to_string(),
                mib(3),
                mib(4),
                fields[1].parse().ok(),
            );
            item.temp_c = fields[2].parse().unwrap_or(0);
            item.power_w = fields[5].parse().unwrap_or(0.0);
            Some(item)
        })
        .collect()
}

#[cfg(target_os = "windows")]
fn system_adapters() -> Vec<(u32, GpuInfo)> {
    use windows::core::PCWSTR;
    use windows::Win32::Graphics::Dxgi::*;
    use windows::Win32::System::Performance::*;

    let mut rows = Vec::new();
    // DXGI supplies the same LUID used by system-wide WDDM counters. A DXGI process
    // memory budget reports only the calling process and is unsuitable for a host reading.
    unsafe {
        let Ok(factory) = CreateDXGIFactory1::<IDXGIFactory1>() else {
            return rows;
        };
        let mut query = 0;
        let querying = PdhOpenQueryW(PCWSTR::null(), 0, &mut query) == 0;
        let mut devices = Vec::new();
        for index in 0.. {
            let Ok(device) = factory.EnumAdapters1(index) else {
                break;
            };
            let mut desc = DXGI_ADAPTER_DESC1::default();
            if device.GetDesc1(&mut desc).is_err()
                || desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE.0 as u32 != 0
            {
                continue;
            }
            let end = desc
                .Description
                .iter()
                .position(|&c| c == 0)
                .unwrap_or(desc.Description.len());
            let name = String::from_utf16_lossy(&desc.Description[..end]);
            let path: Vec<u16> = format!(
                "\\GPU Adapter Memory(luid_0x{:08X}_0x{:08X}_phys_0)\\Dedicated Usage\0",
                desc.AdapterLuid.HighPart as u32, desc.AdapterLuid.LowPart
            )
            .encode_utf16()
            .collect();
            let mut counter = 0;
            let valid = querying
                && PdhAddEnglishCounterW(query, PCWSTR(path.as_ptr()), 0, &mut counter) == 0;
            devices.push((
                desc.VendorId,
                name,
                desc.DedicatedVideoMemory,
                valid.then_some(counter),
            ));
        }
        let sampled = querying && PdhCollectQueryData(query) == 0;
        for (vendor, name, total, counter) in devices {
            let used = counter.filter(|_| sampled).and_then(|counter| {
                let mut value = PDH_FMT_COUNTERVALUE::default();
                let valid = PdhGetFormattedCounterValue(counter, PDH_FMT_LARGE, None, &mut value)
                    == 0
                    && value.CStatus <= 1;
                if valid {
                    u64::try_from(value.Anonymous.largeValue).ok()
                } else {
                    None
                }
            });
            rows.push((
                vendor,
                adapter(
                    name,
                    used.map(|b| b >> 20),
                    Some((total >> 20) as u64),
                    None,
                ),
            ));
        }
        if querying {
            PdhCloseQuery(query);
        }
    }
    rows
}

#[cfg(target_os = "linux")]
fn system_adapters() -> Vec<(u32, GpuInfo)> {
    use std::collections::HashMap;
    use std::fs;
    use std::path::Path;
    use std::sync::OnceLock;

    // PCI IDs can be read locally without launching lspci for each card or sample.
    static NAMES: OnceLock<HashMap<(u32, u32), String>> = OnceLock::new();
    let names = NAMES.get_or_init(|| {
        let mut names = HashMap::new();
        let mut vendor = None;
        let source = [
            "/usr/share/hwdata/pci.ids",
            "/usr/share/misc/pci.ids",
            "/usr/share/pci.ids",
        ]
        .iter()
        .find_map(|p| fs::read_to_string(p).ok())
        .unwrap_or_default();
        for line in source.lines() {
            if line.starts_with('#') || line.is_empty() || line.starts_with("\t\t") {
                continue;
            }
            if let Some(device) = line.strip_prefix('\t') {
                if let (Some(v), Some((id, label))) = (vendor, device.split_once(' ')) {
                    if let Ok(d) = u32::from_str_radix(id, 16) {
                        names.insert((v, d), label.trim().to_string());
                    }
                }
            } else {
                vendor = line
                    .split_whitespace()
                    .next()
                    .and_then(|id| u32::from_str_radix(id, 16).ok());
            }
        }
        names
    });
    let mut cards: Vec<_> = fs::read_dir("/sys/class/drm")
        .into_iter()
        .flatten()
        .flatten()
        .filter(|card| {
            card.file_name().to_str().is_some_and(|s| {
                s.strip_prefix("card")
                    .is_some_and(|n| n.parse::<u16>().is_ok())
            })
        })
        .collect();
    cards.sort_by_key(|card| card.file_name());
    let mut rows = Vec::new();
    for card in cards {
        let path = card.path().join("device");
        let hex = |file| {
            u32::from_str_radix(
                fs::read_to_string(path.join(file))
                    .ok()?
                    .trim()
                    .trim_start_matches("0x"),
                16,
            )
            .ok()
        };
        let Some(vendor) = hex("vendor") else {
            continue;
        };
        let id = hex("device").unwrap_or(0);
        // nvidia-smi uses the marketing name. Ask the NVIDIA kernel driver for that
        // same name so two identical physical GPUs consume two distinct sample rows.
        let nvidia_name = if vendor == 0x10de {
            fs::canonicalize(&path).ok().and_then(|p| {
                let info = Path::new("/proc/driver/nvidia/gpus")
                    .join(p.file_name()?)
                    .join("information");
                fs::read_to_string(info)
                    .ok()?
                    .lines()
                    .find_map(|l| l.strip_prefix("Model:").map(|s| s.trim().to_string()))
            })
        } else {
            None
        };
        let name = nvidia_name
            .or_else(|| {
                fs::read_to_string(path.join("product_name"))
                    .ok()
                    .map(|s| s.trim().to_string())
            })
            .or_else(|| names.get(&(vendor, id)).cloned())
            .unwrap_or_else(|| format!("PCI GPU {vendor:04x}:{id:04x}"));
        let number = |file| {
            fs::read_to_string(path.join(file))
                .ok()?
                .trim()
                .parse::<u64>()
                .ok()
        };
        rows.push((
            vendor,
            adapter(
                name,
                number("mem_info_vram_used").map(|b| b >> 20),
                number("mem_info_vram_total").map(|b| b >> 20),
                number("gpu_busy_percent").map(|p| p.min(100) as u8),
            ),
        ));
    }
    rows
}

#[cfg(target_os = "macos")]
fn system_adapters() -> Vec<(u32, GpuInfo)> {
    static INVENTORY: Mutex<Option<(Instant, Vec<(u32, GpuInfo)>)>> = Mutex::new(None);
    let mut cache = INVENTORY.lock().unwrap_or_else(|e| e.into_inner());
    if let Some((at, rows)) = cache.as_ref() {
        if at.elapsed() < Duration::from_secs(60) {
            return rows.clone();
        }
    }
    let mut rows = Vec::new();
    if let Ok(out) = Command::new("system_profiler")
        .arg("SPDisplaysDataType")
        .output()
    {
        for name in String::from_utf8_lossy(&out.stdout)
            .lines()
            .filter_map(|line| line.trim().strip_prefix("Chipset Model:"))
        {
            rows.push((0, adapter(name.trim().to_string(), None, None, None)));
        }
    }
    *cache = Some((Instant::now(), rows.clone()));
    rows
}

#[cfg(not(any(target_os = "windows", target_os = "linux", target_os = "macos")))]
fn system_adapters() -> Vec<(u32, GpuInfo)> {
    Vec::new()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mixed_inventory_keeps_other_vendors_and_identical_physical_adapters() {
        let names = [
            (0x10de, "NVIDIA A"),
            (0x1002, "AMD B"),
            (0x10de, "NVIDIA A"),
        ];
        let inventory = names
            .map(|(v, name)| (v, adapter(name.into(), None, Some(8192), None)))
            .to_vec();
        let readings = [12, 34]
            .map(|load| adapter("NVIDIA A".into(), Some(1000), None, Some(load)))
            .to_vec();
        let rows = merge(inventory, readings);
        let measured: Vec<_> = rows.iter().filter(|gpu| gpu.name == "NVIDIA A").collect();
        assert_eq!(rows.len(), 3);
        assert_eq!((measured[0].util_pct, measured[1].util_pct), (12, 34));
        assert_eq!(measured[0].vram_total_mb, 8192);
        let amd = rows.iter().find(|gpu| gpu.name == "AMD B").unwrap();
        assert!(amd.vram_used_unavailable && amd.load_unavailable);
    }

    #[test]
    fn ignores_stale_dxgi_instances_when_vendor_inventory_is_available() {
        let stale = adapter("NVIDIA A".into(), None, Some(1024), None);
        let live = adapter("NVIDIA A".into(), Some(16), Some(1024), None);
        let sensor = adapter("NVIDIA A".into(), None, Some(1024), Some(20));
        let rows = merge(vec![(0x10de, stale), (0x10de, live)], vec![sensor]);
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].vram_used_mb, 16);
        assert!(!rows[0].vram_used_unavailable);
    }
}
