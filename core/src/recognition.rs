use base64::{engine::general_purpose::STANDARD, Engine};
use realfft::RealFftPlanner;

const WINDOW: usize = 2048;
const STEP: usize = 128;
const BINS: usize = 720;

// Shazam signature format and peak neighborhoods documented by SongRec
// (https://github.com/marin-m/SongRec). PCM is mono, signed 16-bit LE at 16 kHz.
#[uniffi::export]
pub fn music_fingerprint(pcm: Vec<u8>) -> Option<String> {
    if !(64000..=384000).contains(&pcm.len()) || pcm.len() % 2 != 0 {
        return None;
    }
    let fft = RealFftPlanner::<f32>::new().plan_fft_forward(WINDOW);
    let mut input = fft.make_input_vec();
    let mut output = fft.make_output_vec();
    let mut scratch = fft.make_scratch_vec();
    let window: Vec<_> = (1..=WINDOW)
        .map(|i| (std::f32::consts::PI * i as f32 / 2049.0).sin().powi(2))
        .collect();
    let mut samples = vec![0.0; WINDOW - STEP];
    samples.extend(
        pcm.chunks_exact(2)
            .map(|b| i16::from_le_bytes([b[0], b[1]]) as f32),
    );
    let mut spectra = Vec::new();
    for frame in samples.windows(WINDOW).step_by(STEP) {
        for ((x, sample), weight) in input.iter_mut().zip(frame).zip(&window) {
            *x = sample * weight;
        }
        fft.process_with_scratch(&mut input, &mut output, &mut scratch)
            .ok()?;
        spectra.push(
            output[..BINS]
                .iter()
                .map(|z| z.norm_sqr() / 131072.0)
                .collect::<Vec<_>>(),
        );
    }
    let mut bands: [Vec<u8>; 4] = Default::default();
    let mut previous = [0u32; 4];
    let magnitude = |power: f32| power.ln().max(1.0 / 64.0) * 1477.3 + 6144.0;
    for (time, spectrum) in spectra
        .iter()
        .enumerate()
        .take(spectra.len().saturating_sub(45))
    {
        for bin in 31..=705 {
            let power = spectrum[bin];
            if power < 1.0 / 64.0 || power < spectrum[bin - 1] || power < spectrum[bin + 1] {
                continue;
            }
            // Compare a candidate against nearby spectral peaks in time and frequency.
            let stronger = |dt: i32, first: usize| {
                let Some(row) = spectra.get((time as i32 + dt) as usize) else {
                    return false;
                };
                row[first..first + 3].iter().any(|&value| value >= power)
            };
            if [-10, -7, -4, -3, 1, 2, 5, 8].iter().any(|&dx| {
                [-3, -2, 0, 3]
                    .iter()
                    .any(|&dt| stronger(dt, (bin as i32 + dx) as usize))
            }) {
                continue;
            }
            if [-45, -38, -31, -24, -17, -10, -7, 1, 4, 11, 18, 25, 32, 39]
                .iter()
                .any(|&dt| {
                    [0, 1, 3, 6]
                        .iter()
                        .any(|&shift| stronger(dt + shift, bin - 1))
                })
            {
                continue;
            }
            let center = magnitude(power);
            let left = magnitude(spectrum[bin - 1]);
            let right = magnitude(spectrum[bin + 1]);
            let curvature = 2.0 * center - left - right;
            if curvature <= 0.0 {
                continue;
            }
            let pitch = (bin as i32 * 64 + ((right - left) * 32.0 / curvature) as i32) as u16;
            let band = match u32::from(pitch) * 16000 / (2048 * 64) {
                250..=519 => 0,
                520..=1449 => 1,
                1450..=3499 => 2,
                3500..=5500 => 3,
                _ => continue,
            };
            let bytes = &mut bands[band];
            let time = time as u32;
            if time - previous[band] >= 255 {
                bytes.push(255);
                bytes.extend(time.to_le_bytes());
                previous[band] = time;
            }
            bytes.push((time - previous[band]) as u8);
            bytes.extend((center as u16).to_le_bytes());
            bytes.extend(pitch.to_le_bytes());
            previous[band] = time;
        }
    }
    if bands.iter().all(Vec::is_empty) {
        return None;
    }
    let mut data = vec![0u8; 56];
    for (index, band) in bands.iter().enumerate().filter(|(_, b)| !b.is_empty()) {
        data.extend((0x60030040u32 + index as u32).to_le_bytes());
        data.extend((band.len() as u32).to_le_bytes());
        data.extend(band);
        data.resize(data.len().next_multiple_of(4), 0);
    }
    let size = data.len() as u32 - 48;
    let count = pcm.len() as u32 / 2 + 3840;
    for (offset, value) in [
        (0, 0xcafe2580u32),
        (8, size),
        (12, 0x94119c00),
        (28, 3 << 27),
        (40, count),
        (44, 0x7c0000),
        (48, 0x40000000),
        (52, size),
    ] {
        data[offset..offset + 4].copy_from_slice(&value.to_le_bytes());
    }
    let crc = crc32fast::hash(&data[8..]);
    data[4..8].copy_from_slice(&crc.to_le_bytes());
    Some(format!(
        "data:audio/vnd.shazam.sig;base64,{}",
        STANDARD.encode(data)
    ))
}
