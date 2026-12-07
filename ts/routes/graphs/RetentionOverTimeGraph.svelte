<!--
Copyright: Ankitects Pty Ltd and contributors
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
    const gradientId = `retention-band-gradient-${instances++}`;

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
                <stop class="fine" offset="0" />
                <stop class="fine" offset="0" />
                <stop class="ideal" offset="0" />
                <stop class="ideal" offset="0" />
                <stop class="fine" offset="0" />
                <stop class="fine" offset="0" />
                <stop class="below" offset="0" />
                <stop class="below" offset="1" />
            </linearGradient>
        </defs>
        <rect class="band-gradient" fill="url(#{gradientId})" />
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
    // inside the target, but outside the ideal band: fine, though not ideal
    $fine: #e4f8ec;
    $ideal: #bdeecf;
    $below: #fac7c7;
    // the bands supply the colour here, so the line stays neutral: the review
    // green of --state-review is the same hue as the band it crosses
    $line: #1f2328;

    .band-gradient {
        pointer-events: none;
    }
    stop {
        &.above {
            stop-color: $above;
        }
        &.fine {
            stop-color: $fine;
        }
        &.ideal {
            stop-color: $ideal;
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
            background: $ideal;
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
