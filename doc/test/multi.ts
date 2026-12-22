import { imagePartsA, imagePartsB } from "./imageSrc.js";

const partA = imagePartsA;
const partB = imagePartsB;
const total = partA.length;

const container = document.getElementById("imageContainer")!;
const currentLabel = document.getElementById("currentLabel")!;

let index = 0;

function render(i: number) {
  container.innerHTML = `
    <div class="outBox">
      <div class="imgSection clear">
        <img src="${partA[i]}" />
      </div>
    </div>
    <div class="outBox">
      <div class="imgSection clear">
        <img src="${partB[i]}" />
      </div>
    </div>
  `;
  currentLabel.textContent = `${i + 1} / ${total}`;
}

render(0);

document.getElementById("prevBtn")!.onclick = () => {
  index = (index - 1 + total) % total;
  render(index);
};
document.getElementById("nextBtn")!.onclick = () => {
  index = (index + 1) % total;
  render(index);
};
document.getElementById("submitBtn")!.onclick = () => {
  render(index = (index + 1) % total);
};

document.addEventListener("customSubmit", () => {
  (document.getElementById("submitBtn") as HTMLButtonElement).click();
});
