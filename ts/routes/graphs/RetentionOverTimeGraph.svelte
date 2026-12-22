<!--
Copyright: Anki Software, LLC and contributors
License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
-->
<script context="module" lang="ts">
    let instances = 0;
</script>

<script lang="ts">
    import type { GraphsResponse } from "@generated/anki/stats_pb";
    import * as tr from "@generated/ftl";

    import AxisTicks from "./AxisTicks.svelte";
    import Graph from "./Graph.svelte";
    import type { RevlogRange } from "./graph-helpers";
    import { defaultGraphBounds, GraphRange } from "./graph-helpers";
    import GraphRangeRadios from "./GraphRangeRadios.svelte";
    import HoverColumns from "./HoverColumns.svelte";
    import InputBox from "./InputBox.svelte";
    import NoDataOverlay from "./NoDataOverlay.svelte";
    import { renderRetentionOverTime, targetBand } from "./retention-over-time";

    export let sourceData: GraphsResponse | null = null;
    export let revlogRange: RevlogRange;
    let graphRange: GraphRange = GraphRange.ThreeMonths;

    const bounds = defaultGraphBounds();
    // the page can hold more than one of these graphs, so ids must differ
    const instance = instances++;
    const gradientId = `retention-band-gradient-${instance}`;
    const hatchId = `retention-ideal-hatch-${instance}`;

    let svg: HTMLElement | SVGElement | null = null;

    $: if (sourceData) {
        renderRetentionOverTime(svg as SVGElement, bounds, sourceData, graphRange);
    }
    $: band = sourceData ? targetBand(sourceData) : undefined;

    const title = tr.statisticsRetentionOverTimeTitle();
    const subtitle = tr.statisticsRetentionOverTimeSubtitle();
</script>

<Graph {title} {subtitle}>
    <InputBox>
        <GraphRangeRadios bind:graphRange {revlogRange} followRevlog={true} />
    </InputBox>

    <svg bind:this={svg} viewBox={`0 0 ${bounds.width} ${bounds.height}`}>
        <defs>
            <linearGradient
                class="band-gradient"
                id={gradientId}
                x1="0"
                x2="0"
                y1="0"
                y2="1"
            >
                <stop class="above" offset="0" />
                <stop class="above" offset="0" />
                <stop class="target" offset="0" />
                <stop class="target" offset="0" />
                <stop class="below" offset="0" />
                <stop class="below" offset="1" />
            </linearGradient>
            <pattern
                id={hatchId}
                width="7"
                height="7"
                patternUnits="userSpaceOnUse"
                patternTransform="rotate(45)"
            >
                <line class="hatch-line" x1="0" y1="0" x2="0" y2="7" />
            </pattern>
        </defs>
        <rect class="band-gradient" fill="url(#{gradientId})" />
        <rect class="ideal-hatch" fill="url(#{hatchId})" />
        <path class="retention-line" />
        <HoverColumns />
        <AxisTicks {bounds} />
        <NoDataOverlay {bounds} />
    </svg>

    {#if band}
        <div class="band-key">
            <div>
                <span class="swatch above"></span>
                {tr.statisticsRetentionOverTimeAboveTarget()}
            </div>
            <div>
                <span class="swatch target"></span>
                {tr.statisticsRetentionOverTimeTargetBand({
                    min: String(Math.round(band.min * 100)),
                    max: String(Math.round(band.max * 100)),
                })}
            </div>
            <div>
                <span class="swatch ideal"></span>
                {tr.statisticsRetentionOverTimeIdealBand({
                    min: String(Math.round(band.idealMin * 100)),
                    max: String(Math.round(band.idealMax * 100)),
                })}
            </div>
            <div>
                <span class="swatch below"></span>
                {tr.statisticsRetentionOverTimeBelowTarget()}
            </div>
        </div>
    {/if}
</Graph>

<style lang="scss">
    // The bands are opaque rather than a tint of the page behind them, so the
    // graph reads the same in light and dark mode. Each is what the old
    // translucent band composited to over a white background, deepened a
    // little so the palest of them still separates from its neighbours.
    $above: #f9e8b5;
    // the whole target is one green; the ideal band inside it is marked by
    // diagonal hatching in a deeper green rather than by a colour of its own
    $target: #c9f0d6;
    $hatch: #5cc489;
    $below: #fac7c7;
    // the bands supply the colour here, so the line stays neutral: the review
    // green of --state-review is the same hue as the band it crosses
    $line: #1f2328;

    .band-gradient,
    .ideal-hatch {
        pointer-events: none;
    }
    .hatch-line {
        stroke: $hatch;
        stroke-width: 1.6;
    }
    stop {
        &.above {
            stop-color: $above;
        }
        &.target {
            stop-color: $target;
        }
        &.below {
            stop-color: $below;
        }
    }
    .band-key {
        display: flex;
        flex-direction: column;
        align-items: flex-start;
        width: fit-content;
        margin: 0 auto;
        gap: 0.2em;
        font-size: small;
    }
    .swatch {
        display: inline-block;
        width: 1em;
        height: 0.8em;
        margin-inline-end: 0.3em;
        vertical-align: middle;
        &.above {
            background: $above;
        }
        &.target {
            background: $target;
        }
        &.ideal {
            // the same 45° lines as the pattern in the graph
            background: repeating-linear-gradient(
                -45deg,
                $target 0 3.35px,
                $hatch 3.35px 4.95px
            );
        }
        &.below {
            background: $below;
        }
    }
    .retention-line {
        fill: none;
        stroke: $line;
        stroke-width: 2;
        pointer-events: none;
    }
</style>
