// Draws the /dashboard charts. Each <canvas data-chart> carries its spec as
// JSON, written by server/src/dashboard/view.ts. No animation: charts draw
// once and only redraw on hover or resize.
(() => {
  const Chart = window.Chart;
  if (!Chart) return;

  const SERIES = ["#3987e5", "#d95926", "#199e70", "#c98500", "#d55181"];
  const INK = "rgba(255, 255, 255, 0.92)";
  const MUTED = "rgba(255, 255, 255, 0.5)";
  const GRID = "rgba(255, 255, 255, 0.06)";

  Chart.defaults.animation = false;
  Chart.defaults.color = MUTED;
  Chart.defaults.borderColor = GRID;
  Chart.defaults.font.family = getComputedStyle(document.body).fontFamily;
  Chart.defaults.font.size = 12;

  const tooltip = (percent) => ({
    backgroundColor: "#141414",
    borderColor: "rgba(255, 255, 255, 0.12)",
    borderWidth: 1,
    titleColor: INK,
    bodyColor: INK,
    padding: 10,
    boxPadding: 4,
    usePointStyle: true,
    callbacks: percent ? { label: (ctx) => ` ${ctx.dataset.label}: ${ctx.formattedValue}%` } : {},
  });

  const build = (canvas) => {
    const spec = JSON.parse(canvas.dataset.chart);
    const doughnut = spec.type === "doughnut";
    const datasets = spec.series.map((s, i) => {
      const color = s.color || SERIES[i % SERIES.length];
      if (doughnut) {
        return {
          label: s.name,
          data: s.data,
          backgroundColor: s.data.map((_, j) => SERIES[j % SERIES.length]),
          borderColor: "#000",
          borderWidth: 2,
        };
      }
      const line = (s.type || spec.type) === "line";
      return {
        type: line ? "line" : "bar",
        label: s.name,
        data: s.data,
        borderColor: color,
        backgroundColor: color,
        borderWidth: line ? 2 : 0,
        borderRadius: line ? 0 : 4,
        borderSkipped: "start",
        maxBarThickness: 28,
        pointRadius: 0,
        pointHoverRadius: 4,
        pointHitRadius: 12,
        cubicInterpolationMode: "monotone",
        borderDash: s.dashed ? [4, 4] : undefined,
      };
    });

    const valueAxis = {
      beginAtZero: true,
      stacked: !!spec.stacked,
      border: { display: false },
      grid: { color: GRID },
      ticks: { precision: 0, maxTicksLimit: 5, callback: spec.percent ? (v) => `${v}%` : undefined },
    };
    const labelAxis = {
      stacked: !!spec.stacked,
      border: { display: false },
      grid: { display: false },
      ticks: spec.horizontal ? { color: INK, autoSkip: false } : { maxRotation: 0, autoSkipPadding: 16 },
    };

    new Chart(canvas, {
      type: doughnut ? "doughnut" : "bar",
      data: { labels: spec.labels, datasets },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        indexAxis: spec.horizontal ? "y" : "x",
        cutout: doughnut ? "68%" : undefined,
        interaction: doughnut ? { mode: "nearest" } : { mode: "index", intersect: false },
        plugins: {
          legend: {
            display: !!spec.legend,
            position: doughnut ? "right" : "top",
            align: "start",
            labels: { color: INK, usePointStyle: true, pointStyle: "circle", boxWidth: 8, boxHeight: 8, padding: 14 },
          },
          tooltip: tooltip(spec.percent),
        },
        scales: doughnut ? {} : spec.horizontal ? { x: valueAxis, y: labelAxis } : { x: labelAxis, y: valueAxis },
      },
    });
  };

  document.querySelectorAll("canvas[data-chart]").forEach(build);
})();
