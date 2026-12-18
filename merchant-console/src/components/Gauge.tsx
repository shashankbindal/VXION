interface GaugeProps {
  label: string;
  hint: string;
  value: number;
  min: number;
  max: number;
  unit?: string;
}

/** Labelled horizontal gauge drawn in SVG. Values outside [min, max] clamp visually only. */
export function Gauge({ label, hint, value, min, max, unit = "" }: GaugeProps) {
  const ratio = Math.min(1, Math.max(0, (value - min) / (max - min)));
  const text = `${value.toFixed(2)}${unit}`;
  return (
    <div className="gauge">
      <div className="gauge-head">
        <span className="gauge-label">{label}</span>
        <strong>{text}</strong>
      </div>
      <svg
        role="meter"
        aria-label={label}
        aria-valuemin={min}
        aria-valuemax={max}
        aria-valuenow={value}
        aria-valuetext={text}
        viewBox="0 0 100 8"
        preserveAspectRatio="none"
        className="gauge-svg"
      >
        <rect x="0" y="0" width="100" height="8" rx="4" className="gauge-track" />
        <rect x="0" y="0" width={ratio * 100} height="8" rx="4" className="gauge-fill" />
      </svg>
      <div className="gauge-scale">
        <span>{min}</span>
        <span>{hint}</span>
        <span>{max}</span>
      </div>
    </div>
  );
}
