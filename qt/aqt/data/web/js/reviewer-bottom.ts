/* Copyright: Anki Software, LLC and contributors
 * License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html */

/* eslint
@typescript-eslint/no-unused-vars: "off",
*/

let time: number; // set in python code
let timerStopped = false;

let maxTime = 0;

function updateTime(): void {
    const timeNode = document.getElementById("time");
    if (maxTime === 0) {
        timeNode.textContent = "";
        return;
    }
    time = Math.min(maxTime, time);
    const m = Math.floor(time / 60);
    const s = time % 60;
    const sStr = String(s).padStart(2, "0");
    const timeString = `${m}:${sStr}`;

    if (maxTime === time) {
        timeNode.innerHTML = `<font color=red>${timeString}</font>`;
    } else {
        timeNode.textContent = timeString;
    }
}

let intervalId: number | undefined;

function showQuestion(txt: string, maxTime_: number): void {
    showAnswer(txt);
    time = 0;
    maxTime = maxTime_;
    updateTime();

    if (intervalId !== undefined) {
        clearInterval(intervalId);
    }

    intervalId = setInterval(function() {
        if (!timerStopped) {
            time += 1;
            updateTime();
        }
    }, 1000);
}

function showAnswer(txt: string, stopTimer = false): void {
    document.getElementById("middle").innerHTML = txt;
    timerStopped = stopTimer;
    placeRetrievability();
}

/** Puts the card's predicted recall in the middle of the gap between the answer
 * buttons and the buttons at the end, which add-ons may add to. In a narrow
 * window, which hides the latter, it goes to the edge of the window. */
function placeRetrievability(): void {
    const label = document.getElementById("retrievability");
    const answerButton = Array.from(document.querySelectorAll("#middle button")).pop();
    if (!label || !answerButton) {
        return;
    }
    const margin = 12;
    const button = answerButton.getBoundingClientRect();
    const width = label.offsetWidth;
    const endButtons = Array.from(document.querySelectorAll("#outer button"))
        .map((node) => node.getBoundingClientRect())
        // hidden buttons have no width
        .filter((rect) => rect.width > 0 && rect.left >= button.right)
        .map((rect) => rect.left);
    const left = endButtons.length
        ? (button.right + Math.min(...endButtons) - width) / 2
        : window.innerWidth - margin - width;
    label.style.left = `${left}px`;
    label.style.top = `${(button.top + button.bottom) / 2}px`;
    // rather not shown than on top of a button
    label.style.visibility = left < button.right + 2 ? "hidden" : "visible";
}

window.addEventListener("resize", placeRetrievability);

function selectedAnswerButton(): string {
    const node = document.activeElement as HTMLElement;
    if (!node) {
        return;
    }
    return node.dataset.ease;
}
