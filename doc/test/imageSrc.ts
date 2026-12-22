// A/B 切片：每题上下切成 imageNA.png / imageNB.png，glob 按路径排序（image1A, image2A...）
const partsA = import.meta.glob("./images/*A.png", { eager: true, import: "default" });
const partsB = import.meta.glob("./images/*B.png", { eager: true, import: "default" });

const imgs = import.meta.glob(["./images/*.png", "!./images/*A.png", "!./images/*B.png"], {
  eager: true,
});
console.log(imgs);
export const imageSrc = [
  ...Object.values(imgs).map((img) => (img as { default: string }).default),
];
// 切片按 index 对应（image1A↔image1B）
export const imagePartsA = Object.values(partsA) as string[];
export const imagePartsB = Object.values(partsB) as string[];
